#include "heif_decode.hpp"
#include "third_party/lcms2/include/lcms2.h"
#include "image_orientation.hpp"
#include <libheif/heif.h>
#include <libheif/heif_items.h>
#include <avif/avif.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <thread>
#include <optional>
#include <cstdlib>

namespace spk::android_io {
namespace {
using RGB = std::array<float,3>;
using Bytes = std::vector<uint8_t>;
template<class T, auto Free> using Owner = std::unique_ptr<T, decltype(Free)>;
using Context = Owner<heif_context, heif_context_free>;
using Handle = Owner<heif_image_handle, heif_image_handle_release>;
using Image = Owner<heif_image, heif_image_release>;
void need(bool ok, const char* why) { if (!ok) throw std::runtime_error(why); }
void checked(heif_error e) { if(e.code != heif_error_Ok) throw std::runtime_error(e.message ? e.message : "HEIF decode failed"); }
void checked(avifResult e) { if(e != AVIF_RESULT_OK) throw std::runtime_error(avifResultToString(e)); }
void dimensions(int w,int h) { need(w>0 && h>0 && w<=100000 && h<=100000 && uint64_t(w)*h<=256ULL*1024*1024,"invalid HEIF dimensions"); }
int threads() { return std::clamp(int(std::thread::hardware_concurrency()/2),1,4); }

// All codecs expose their original planar integers. No RGB convenience decoder
// is used: those paths clip out-of-gamut YUV conversion and can tone-map HDR.
struct Plane {
    const uint8_t* p=nullptr; size_t stride=0; int w=0,h=0,bits=8;
    float at(int x,int y) const {
        need(p && w>0 && h>0 && bits>=8 && bits<=16 && stride>=size_t(w)*(bits>8?2:1),"invalid HEIF plane");
        x=std::clamp(x,0,w-1); y=std::clamp(y,0,h-1);
        const auto* a=p+size_t(y)*stride+size_t(x)*(bits>8?2:1);
        uint16_t v=*a; if(bits>8) std::memcpy(&v,a,2);
        return float(v);
    }
    float sample(int x,int y,int width,int height) const {
        // Bilinear chroma/gain upsampling, never a precision-losing Bitmap.
        const float sx=(x+.5f)*w/width-.5f, sy=(y+.5f)*h/height-.5f;
        const int ix=int(std::floor(sx)), iy=int(std::floor(sy));
        return std::lerp(std::lerp(at(ix,iy),at(ix+1,iy),sx-ix),
                         std::lerp(at(ix,iy+1),at(ix+1,iy+1),sx-ix),sy-iy);
    }
};
struct Raster {
    int w=0,h=0,primaries=1,transfer=13,matrix=6; bool full=true, rgb=false, mono=false;
    std::array<Plane,3> planes;
    Bytes icc;
    RGB encoded(int x,int y) const {
        RGB v{};
        for(int c=0;c<(mono?1:3);++c) v[c]=planes[c].sample(x,y,w,h);
        const int bits=planes[0].bits;
        const float max=float((1u<<bits)-1), scale=float(1u<<(bits-8));
        if(rgb) { for(auto& f:v) f/=max; return v; }
        const float yy=full?v[0]/max:(v[0]-16*scale)/(219*scale);
        if(mono) return {yy,yy,yy};
        // Identity YUV is actually G,B,R and uses full-range components.
        if(matrix==0) {need(full,"limited-range identity YUV is invalid");return {v[2]/max,v[0]/max,v[1]/max};}
        const float cb=(v[1]-128*scale)/(full?max:224*scale);
        const float cr=(v[2]-128*scale)/(full?max:224*scale);
        float kr,kb;
        switch(matrix) {
            case 1: kr=.2126f;kb=.0722f;break;
            case 2: case 5: case 6: kr=.299f;kb=.114f;break;
            case 4: kr=.30f;kb=.11f;break;
            case 7: kr=.212f;kb=.087f;break;
            case 9: kr=.2627f;kb=.0593f;break;
            case 8: return {yy-cb+cr,yy+cb,yy-cb-cr};
            default: throw std::runtime_error("unsupported HEIF YUV matrix (not reduced to SDR)");
        }
        const float r=yy+2*(1-kr)*cr,b=yy+2*(1-kb)*cb;
        return {r,(yy-kr*r-kb*b)/(1-kr-kb),b};
    }
};

float inverse(float v,int transfer) {
    switch(transfer) {
        case 2: case 13: return v<=.04045f?v/12.92f:std::pow((v+.055f)/1.055f,2.4f);
        case 1: case 6: case 14: case 15: return v<.081f?v/4.5f:std::pow((v+.099f)/1.099f,1/.45f);
        case 4: return std::copysign(std::pow(std::abs(v),2.2f),v);
        case 5: return std::copysign(std::pow(std::abs(v),2.8f),v);
        case 8: return v;
        case 16: {
            const float p=std::pow(std::abs(v),1/78.84375f);
            return std::copysign(std::pow(std::max(p-.8359375f,0.f)/std::max(18.8515625f-18.6875f*p,1e-7f),1/.1593017578125f)*10000/203,v);
        }
        case 18: return std::copysign(std::abs(v)<=.5f?v*v/3:(std::exp((std::abs(v)-.55991073f)/.17883277f)+.28466892f)/12,v);
        default: throw std::runtime_error("unsupported HEIF transfer characteristic (not reduced to SDR)");
    }
}

using Matrix=std::array<RGB,3>;
Matrix coefficients(cmsHTRANSFORM transform){
    const float basis[9]{1,0,0,0,1,0,0,0,1};Matrix m{};
    cmsDoTransform(transform,basis,m.data(),3);return m;
}
RGB multiply(const Matrix& m,RGB v){
    RGB out{};for(int c=0;c<3;++c)for(int i=0;i<3;++i)out[c]+=m[i][c]*v[i];return out;
}
struct Color {
    cmsHPROFILE input=nullptr,dest=nullptr; cmsHTRANSFORM transform=nullptr; int transfer;
    std::array<cmsToneCurve*,3> iccCurves{};
    RGB luma{.2126f,.7152f,.0722f};
    Matrix matrix{};
    Color(const Raster& r):transfer(r.transfer) {
      try {
        if(r.primaries==9)luma={.2627f,.678f,.0593f};
        else if(r.primaries==12)luma={.2289746f,.6917385f,.0792869f};
        float p[8]; avifColorPrimariesGetValues(uint16_t(r.primaries==2?1:r.primaries),p);
        cmsCIExyY white{p[6],p[7],1}; cmsCIExyYTRIPLE prim{{p[0],p[1],1},{p[2],p[3],1},{p[4],p[5],1}};
        auto* g=cmsBuildGamma(nullptr,1); cmsToneCurve* curves[]{g,g,g};
        if(!r.icc.empty() && r.transfer!=16 && r.transfer!=18) {
            input=cmsOpenProfileFromMem(r.icc.data(),uint32_t(r.icc.size()));
            if(!input || cmsGetColorSpace(input)!=cmsSigRgbData || !cmsIsMatrixShaper(input)) {
                cmsFreeToneCurve(g);throw std::runtime_error("HEIF requires an RGB matrix ICC profile");
            }
            constexpr cmsTagSignature tags[]{cmsSigRedTRCTag,cmsSigGreenTRCTag,cmsSigBlueTRCTag};
            for(int c=0;c<3;++c){auto* curve=static_cast<const cmsToneCurve*>(cmsReadTag(input,tags[c]));
                if(!curve){cmsFreeToneCurve(g);throw std::runtime_error("HEIF ICC missing transfer curve");}
                iccCurves[c]=cmsDupToneCurve(curve);
                if(!iccCurves[c]){cmsFreeToneCurve(g);throw std::runtime_error("cannot read HEIF ICC curve");}
            }
            for(auto tag:tags)if(!cmsWriteTag(input,tag,g)){cmsFreeToneCurve(g);throw std::runtime_error("cannot linearize HEIF ICC");}
        }
        else input=cmsCreateRGBProfile(&white,&prim,curves);
        cmsCIExyY dw{.3127,.3290,1};cmsCIExyYTRIPLE dp{{.64,.33,1},{.30,.60,1},{.15,.06,1}};
        dest=cmsCreateRGBProfile(&dw,&dp,curves);cmsFreeToneCurve(g);
        need(input && dest,"invalid HEIF ICC/primaries");
        transform=cmsCreateTransform(input,TYPE_RGB_FLT,dest,TYPE_RGB_FLT,INTENT_RELATIVE_COLORIMETRIC,cmsFLAGS_NOOPTIMIZE|cmsFLAGS_NOCACHE);
        need(transform,"cannot transform HEIF float color");
        matrix=coefficients(transform);
        if(!r.icc.empty() && r.transfer!=16 && r.transfer!=18) transfer=-1;
      } catch (...) { release(); throw; }
    }
    void release(){if(transform)cmsDeleteTransform(transform);if(input)cmsCloseProfile(input);if(dest)cmsCloseProfile(dest);for(auto* c:iccCurves)if(c)cmsFreeToneCurve(c);}
    ~Color(){release();}
    Color(const Color&)=delete;
    RGB linear(RGB v) const {
        if(transfer>=0)for(auto& f:v)f=inverse(f,transfer);
        else for(int c=0;c<3;++c)v[c]=cmsEvalToneCurveFloat(iccCurves[c],v[c]);
        if(transfer==18) {
            // BT.2100 HLG OOTF, 1000-nit reference display, 203-nit SDR white.
            const float y=luma[0]*v[0]+luma[1]*v[1]+luma[2]*v[2];
            const float factor=std::pow(std::abs(y),.2f)*1000/203;
            for(auto& f:v)f*=factor;
        }
        return v;
    }
    RGB srgb(RGB v) const { return multiply(matrix,v); }
};

struct Gain {
    bool present=false,apply=true;
    bool apple=false; float headroom=1;
    std::array<float,3> lo{},hi{},gamma{1,1,1},base{},alternate{};
    std::unique_ptr<Color> alternateColor;
    std::optional<Matrix> toAlternate;
};
void validate(const Gain& g) {
    for(int c=0;c<3;++c)need(std::isfinite(g.lo[c])&&std::isfinite(g.hi[c])&&g.hi[c]>=g.lo[c]&&
        std::isfinite(g.gamma[c])&&g.gamma[c]>0&&std::isfinite(g.base[c])&&std::isfinite(g.alternate[c]),"invalid HEIF gain metadata");
}
LinearImage render(const Raster& r,const Raster* map,const Gain& gain,int edge) {
    dimensions(r.w,r.h);Color color(r);LinearImage out;
    if(map)dimensions(map->w,map->h);
    // Convert at source resolution before resizing in linear light. Export always edge=0.
    const double ratio=edge>0?std::min(1.0,double(edge)/std::max(r.w,r.h)):1.0;
    out.width=std::max(1,int(std::lround(r.w*ratio)));out.height=std::max(1,int(std::lround(r.h*ratio)));
    out.developer="native-hdr-heif";out.rgb.assign(size_t(out.width)*out.height*3,0);
    std::vector<RGB> row(r.w);std::vector<RGB> transformed(r.w);
    // Accumulate linear-light box averages one source row at a time. A 48MP
    // preview no longer allocates a second 576MB full-resolution float buffer.
    const double sx=double(r.w)/out.width,sy=double(r.h)/out.height;
    for(int y=0;y<r.h;++y){
      for(int x=0;x<r.w;++x){
        RGB v=color.linear(r.encoded(x,y));
        if(map && gain.apply) {
            const float mx=(x+.5f)*map->w/r.w-.5f,my=(y+.5f)*map->h/r.h-.5f;
            const int ix=int(std::floor(mx)),iy=int(std::floor(my));RGB g{};
            const auto a=map->encoded(std::clamp(ix,0,map->w-1),std::clamp(iy,0,map->h-1));
            const auto b=map->encoded(std::clamp(ix+1,0,map->w-1),std::clamp(iy,0,map->h-1));
            const auto c0=map->encoded(std::clamp(ix,0,map->w-1),std::clamp(iy+1,0,map->h-1));
            const auto d=map->encoded(std::clamp(ix+1,0,map->w-1),std::clamp(iy+1,0,map->h-1));
            for(int c=0;c<3;++c)g[c]=std::lerp(std::lerp(a[c],b[c],mx-ix),std::lerp(c0[c],d[c],mx-ix),my-iy);
            if(gain.toAlternate) v=multiply(*gain.toAlternate,v);
            for(int c=0;c<3;++c) {
                const float boost=gain.apple?1+(gain.headroom-1)*std::pow(std::clamp(g[c],0.f,1.f),1.961f):
                    std::exp2(std::lerp(gain.lo[c],gain.hi[c],std::pow(std::clamp(g[c],0.f,1.f),1/gain.gamma[c])));
                v[c]=(v[c]+gain.base[c])*boost-gain.alternate[c];
            }
        }
        row[x]=v;
      }
      // LCMS floating tone curves can clamp negative input even for gamma=1.
      // Extract its chromatic adaptation matrix, then multiply signed RGB ourselves.
      const auto& matrix=gain.alternateColor && gain.apply?gain.alternateColor->matrix:color.matrix;
      for(int x=0;x<r.w;++x)transformed[x]=multiply(matrix,row[x]);
      for(const auto& v:transformed)for(float f:v)need(std::isfinite(f),"non-finite HEIF sample");
      if(r.w==out.width && r.h==out.height){std::copy_n(transformed.data()->data(),size_t(r.w)*3,out.rgb.data()+size_t(y)*r.w*3);continue;}
      const int dy0=int(std::floor(y/sy)),dy1=std::min(out.height-1,int(std::floor((y+1)/sy)));
      for(int dy=dy0;dy<=dy1;++dy){
        const double wy=std::max(0.0,std::min((dy+1)*sy,y+1.0)-std::max(dy*sy,double(y)))/sy;
        for(int dx=0;dx<out.width;++dx){const double x0=dx*sx,x1=(dx+1)*sx;double sums[3]{};
          for(int x=int(std::floor(x0));x<std::min(r.w,int(std::ceil(x1)));++x){const double wx=std::min(x1,x+1.0)-std::max(x0,double(x));for(int c=0;c<3;++c)sums[c]+=wx*transformed[x][c];}
          for(int c=0;c<3;++c)out.rgb[(size_t(dy)*out.width+dx)*3+c]+=float(wy*sums[c]/sx);
        }
      }
    }
    for(float v:out.rgb)need(std::isfinite(v),"non-finite HEIF sample");
    return edge>0 && edge<std::max(out.width,out.height)?scaled_linear(out,edge):std::move(out);
}

Raster avifRaster(const avifImage* im) {
    Raster r;r.w=int(im->width);r.h=int(im->height);r.full=im->yuvRange==AVIF_RANGE_FULL;
    r.primaries=im->colorPrimaries;r.transfer=im->transferCharacteristics;r.matrix=im->matrixCoefficients;
    r.mono=im->yuvFormat==AVIF_PIXEL_FORMAT_YUV400;
    if(im->icc.size)r.icc.assign(im->icc.data,im->icc.data+im->icc.size);
    avifPixelFormatInfo format;avifGetPixelFormatInfo(im->yuvFormat,&format);
    for(int c=0;c<(r.mono?1:3);++c){
        int sx=c?format.chromaShiftX:0,sy=c?format.chromaShiftY:0;
        r.planes[c]={im->yuvPlanes[c],im->yuvRowBytes[c],(r.w+(1<<sx)-1)>>sx,(r.h+(1<<sy)-1)>>sy,int(im->depth)};
    }
    return r;
}
float fraction(avifSignedFraction f){need(f.d!=0,"invalid gain denominator");return float(f.n)/f.d;}
float fraction(avifUnsignedFraction f){need(f.d!=0,"invalid gain denominator");return float(f.n)/f.d;}
void avifTransform(LinearImage& image,const avifImage* im) {
    avifCropRect crop{0,0,im->width,im->height};avifDiagnostics diag{};
    if(im->transformFlags & AVIF_TRANSFORM_CLAP)need(avifCropRectFromCleanApertureBox(&crop,&im->clap,im->width,im->height,&diag),"invalid AVIF clean aperture");
    int angle=(im->transformFlags&AVIF_TRANSFORM_IROT)?im->irot.angle:0;
    const bool mirror=im->transformFlags&AVIF_TRANSFORM_IMIR;
    if(!angle&&!mirror&&crop.width==im->width&&crop.height==im->height)return;
    const int w=int(crop.width),h=int(crop.height),ow=angle%2?h:w,oh=angle%2?w:h;
    std::vector<float> out(size_t(ow)*oh*3);
    for(int y=0;y<oh;++y)for(int x=0;x<ow;++x){
        int rx=x,ry=y;
        // HEIF applies rotation then mirror, in property order emitted by libavif.
        if(mirror){if(im->imir.axis==0)ry=oh-1-ry;else rx=ow-1-rx;}
        int sx,sy;
        switch(angle){case 1:sx=w-1-ry;sy=rx;break;case 2:sx=w-1-rx;sy=h-1-ry;break;case 3:sx=ry;sy=h-1-rx;break;default:sx=rx;sy=ry;}
        std::copy_n(image.rgb.data()+((size_t(sy+crop.y)*image.width)+sx+crop.x)*3,3,out.data()+(size_t(y)*ow+x)*3);
    }
    image.width=ow;image.height=oh;image.rgb.swap(out);
}

bool decodeAvif(const std::string& path,int edge,LinearImage& out) {
    Owner<avifDecoder,avifDecoderDestroy> decoder(avifDecoderCreate(),avifDecoderDestroy);
    need(bool(decoder),"cannot allocate AVIF decoder");decoder->maxThreads=threads();
    decoder->imageContentToDecode=AVIF_IMAGE_CONTENT_ALL;
    checked(avifDecoderSetIOFile(decoder.get(),path.c_str()));checked(avifDecoderParse(decoder.get()));
    dimensions(int(decoder->image->width),int(decoder->image->height));
    checked(avifDecoderNextImage(decoder.get()));auto* im=decoder->image;
    Raster base=avifRaster(im),map;Gain gain;
    if(im->gainMap){
        auto* m=im->gainMap;need(m->image,"missing AVIF gain map");map=avifRaster(m->image);gain.present=true;
        gain.apply=fraction(m->alternateHdrHeadroom)>fraction(m->baseHdrHeadroom);
        for(int c=0;c<3;++c){gain.lo[c]=fraction(m->gainMapMin[c]);gain.hi[c]=fraction(m->gainMapMax[c]);gain.gamma[c]=fraction(m->gainMapGamma[c]);gain.base[c]=fraction(m->baseOffset[c]);gain.alternate[c]=fraction(m->alternateOffset[c]);}
        validate(gain);
        if(!m->useBaseColorSpace && gain.apply) {
            Raster alt;alt.primaries=m->altColorPrimaries;alt.transfer=8;
            if(m->altICC.size)alt.icc.assign(m->altICC.data,m->altICC.data+m->altICC.size);
            gain.alternateColor=std::make_unique<Color>(alt);
            Color source(base);
            Owner<void,cmsDeleteTransform> tx(cmsCreateTransform(source.input,TYPE_RGB_FLT,gain.alternateColor->input,TYPE_RGB_FLT,
                INTENT_RELATIVE_COLORIMETRIC,cmsFLAGS_NOOPTIMIZE|cmsFLAGS_NOCACHE),cmsDeleteTransform);
            need(bool(tx),"cannot convert gain map working primaries");gain.toAlternate=coefficients(tx.get());
        }
    }
    out=render(base,gain.present?&map:nullptr,gain,im->transformFlags?0:edge);avifTransform(out,im);
    if(edge>0 && edge<std::max(out.width,out.height))out=scaled_linear(out,edge);return true;
}

Raster heifRaster(const heif_image* image) {
    Raster r;r.w=heif_image_get_primary_width(image);r.h=heif_image_get_primary_height(image);
    auto space=heif_image_get_colorspace(image);r.rgb=space==heif_colorspace_RGB;r.mono=space==heif_colorspace_monochrome;
    heif_color_profile_nclx* n=nullptr;
    if(heif_image_get_nclx_color_profile(image,&n).code==heif_error_Ok&&n){r.primaries=n->color_primaries;r.transfer=n->transfer_characteristics;r.matrix=n->matrix_coefficients;r.full=n->full_range_flag;heif_nclx_color_profile_free(n);}
    const size_t icc=heif_image_get_raw_color_profile_size(image);need(icc<=16*1024*1024,"HEIF ICC too large");
    if(icc){r.icc.resize(icc);checked(heif_image_get_raw_color_profile(image,r.icc.data()));}
    for(int c=0;c<(r.mono?1:3);++c){
        auto channel=heif_channel((r.rgb?int(heif_channel_R):int(heif_channel_Y))+c);size_t stride;
        const auto* p=heif_image_get_plane_readonly2(image,channel,&stride);
        r.planes[c]={p,stride,heif_image_get_width(image,channel),heif_image_get_height(image,channel),heif_image_get_bits_per_pixel_range(image,channel)};
    }
    return r;
}
Image decodeHandle(const heif_image_handle* handle) {
    Owner<heif_decoding_options,heif_decoding_options_free> options(heif_decoding_options_alloc(),heif_decoding_options_free);
    need(bool(options),"cannot allocate HEIF options");options->convert_hdr_to_8bit=0;
    options->output_image_nclx_profile_passthrough=1;options->num_codec_threads=threads();
    heif_image* result=nullptr;checked(heif_decode_image(handle,&result,heif_colorspace_undefined,heif_chroma_undefined,options.get()));
    return Image(result,heif_image_release);
}

uint32_t fourcc(const char* s) {return uint32_t(uint8_t(s[0]))<<24|uint32_t(uint8_t(s[1]))<<16|uint32_t(uint8_t(s[2]))<<8|uint8_t(s[3]);}
struct Reader {
    const uint8_t* p;size_t n,pos=0;
    uint32_t u(int bytes){need(pos<=n && size_t(bytes)<=n-pos,"truncated HDR metadata");uint32_t v=0;while(bytes--)v=(v<<8)|p[pos++];return v;}
    float fraction(bool sign=false){uint32_t v=u(4),d=u(4);need(d!=0,"invalid HDR denominator");return sign?float(int32_t(v))/d:float(v)/d;}
};
Gain isoGain(const Bytes& b) {
    Reader rd{b.data(),b.size()};need(rd.u(1)==0,"unsupported ISO gain map version");need(rd.u(2)==0,"unsupported ISO gain map minimum version");rd.u(2);
    uint32_t flags=rd.u(1);Gain g;g.present=true;
    const float base=rd.fraction(),alt=rd.fraction();need(std::isfinite(base)&&std::isfinite(alt),"invalid ISO HDR headroom");g.apply=alt>base;
    // HEIF tmap alternate colour profiles are checked separately when needed.
    need((flags&64)!=0,"ISO HEIF gain map requires base colour space");
    const int channels=flags&128?3:1;
    for(int c=0;c<channels;++c){g.lo[c]=rd.fraction(true);g.hi[c]=rd.fraction(true);g.gamma[c]=rd.fraction();g.base[c]=rd.fraction(true);g.alternate[c]=rd.fraction(true);}
    for(int c=channels;c<3;++c){g.lo[c]=g.lo[0];g.hi[c]=g.hi[0];g.gamma[c]=g.gamma[0];g.base[c]=g.base[0];g.alternate[c]=g.alternate[0];}
    validate(g);return g;
}
Bytes itemData(const heif_context* ctx,heif_item_id id) {
    uint8_t* p=nullptr;size_t size=0;checked(heif_item_get_item_data(ctx,id,nullptr,&p,&size));
    if(size>16*1024*1024){heif_release_item_data(ctx,&p);throw std::runtime_error("HDR metadata too large");}
    Bytes result;if(size)result.assign(p,p+size);heif_release_item_data(ctx,&p);return result;
}
std::optional<float> appleExif(const Bytes& b) {
    // HEIF Exif starts with a big-endian TIFF offset, unlike JPEG's Exif prefix.
    size_t off=0;if(b.size()>=4){Reader rd{b.data(),b.size()};off=4+rd.u(4);}
    if(off+8>b.size())return {};
    const auto* p=b.data()+off;const size_t n=b.size()-off;
    const bool le=p[0]=='I'&&p[1]=='I';if(!le && !(p[0]=='M'&&p[1]=='M'))return {};
    auto u=[&](size_t pos,int count)->uint32_t {need(pos<=n && size_t(count)<=n-pos,"truncated Exif HDR metadata");uint32_t v=0;for(int j=0;j<count;++j)v|=uint32_t(p[pos+j])<<(8*(le?j:count-1-j));return v;};
    size_t dir=u(4,4);
    for(int level=0;level<2;++level){
        if(dir+2>n)return {};size_t next=0;const uint32_t count=u(dir,2);need(count<=4096,"invalid Exif directory");
        for(uint32_t i=0;i<count;++i){size_t e=dir+2+12*i;const uint32_t tag=u(e,2),type=u(e+2,2),num=u(e+4,4),v=u(e+8,4);
            if(tag==0x8769 && type==4 && num==1)next=v;
            if(tag!=0x927c || type!=7 || v>n || num>n-v || num<16)continue;
            const uint8_t sig[]{'A','p','p','l','e',' ','i','O','S',0,0,1,'M','M'};const auto* m=p+v;
            if(std::memcmp(m,sig,sizeof(sig)))continue;
            auto mu=[&](size_t a,int z){need(a<=num && size_t(z)<=num-a,"truncated Apple maker note");uint32_t val=0;while(z--)val=(val<<8)|m[a++];return val;};
            std::optional<float> maker33;float maker48=0;const uint32_t mc=mu(14,2);need(mc<=4096,"invalid Apple maker note");
            for(uint32_t j=0;j<mc;++j){size_t e0=16+j*12;uint32_t tag0=mu(e0,2);if((tag0==33||tag0==48)&&mu(e0+2,2)==10&&mu(e0+4,4)==1){size_t a=mu(e0+8,4);int32_t den=int32_t(mu(a+4,4));need(den!=0,"invalid Apple HDR rational");float v0=float(int32_t(mu(a,4)))/den;if(tag0==33)maker33=v0;else maker48=v0;}}
            if(maker33){float stops=*maker33<1?(maker48<=.01f?-20*maker48+1.8f:-.101f*maker48+1.601f):(maker48<=.01f?-70*maker48+3:-.303f*maker48+2.303f);float headroom=std::exp2(std::max(stops,0.f));need(std::isfinite(headroom),"invalid Apple HDR headroom");return headroom;}
        }
        if(!next)break;dir=next;
    }
    return {};
}
std::optional<float> appleHeadroom(const heif_image_handle* h) {
    const int count=heif_image_handle_get_number_of_metadata_blocks(h,nullptr);need(count<=4096,"too many HEIF metadata items");
    std::vector<heif_item_id> ids(count);heif_image_handle_get_list_of_metadata_block_IDs(h,nullptr,ids.data(),count);
    std::optional<float> result;
    for(auto id:ids){size_t size=heif_image_handle_get_metadata_size(h,id);need(size<=16*1024*1024,"HEIF metadata too large");Bytes b(size);checked(heif_image_handle_get_metadata(h,id,b.data()));
        const char* type=heif_image_handle_get_metadata_type(h,id);
        if(type && std::strcmp(type,"Exif")==0){auto v=appleExif(b);if(v && !result)result=v;}
        else {std::string xml(b.begin(),b.end());const char* name="HDRGainMapHeadroom";size_t pos=xml.find(name);
            if(pos!=std::string::npos){pos+=std::strlen(name);while(pos<xml.size()&&(xml[pos]=='='||xml[pos]==' '||xml[pos]=='\''||xml[pos]=='"'||xml[pos]=='>'))++pos;char* end=nullptr;float v=std::strtof(xml.c_str()+pos,&end);need(end!=xml.c_str()+pos&&std::isfinite(v)&&v>=1,"invalid Apple HDR headroom");return v;}}
    }
    return result;
}
bool decodeHeif(const std::string& path,int edge,LinearImage& out) {
    Context ctx(heif_context_alloc(),heif_context_free);need(bool(ctx),"cannot allocate HEIF context");
    heif_context_set_max_decoding_threads(ctx.get(),1);checked(heif_context_read_from_file(ctx.get(),path.c_str(),nullptr));
    heif_image_handle* p=nullptr;checked(heif_context_get_primary_image_handle(ctx.get(),&p));Handle handle(p,heif_image_handle_release);
    dimensions(heif_image_handle_get_width(handle.get()),heif_image_handle_get_height(handle.get()));
    auto image=decodeHandle(handle.get());auto raster=heifRaster(image.get());
    Gain gain;Image gainImage(nullptr,heif_image_release);Raster map;
    // ISO 21496-1 tone-map items reference the base and gain map using dimg.
    const int itemCount=heif_context_get_number_of_items(ctx.get());need(itemCount>=0&&itemCount<=16384,"too many HEIF items");
    std::vector<heif_item_id> items(itemCount);heif_context_get_list_of_item_IDs(ctx.get(),items.data(),itemCount);
    for(auto id:items)if(heif_item_get_item_type(ctx.get(),id)==fourcc("tmap")){
        for(int i=0;i<itemCount;++i){uint32_t type=0;heif_item_id* refs=nullptr;size_t n=heif_context_get_item_references(ctx.get(),id,i,&type,&refs);if(!n)break;
            bool match=type==fourcc("dimg")&&n==2&&refs[0]==heif_image_handle_get_item_id(handle.get());heif_item_id mapId=match?refs[1]:0;heif_release_item_references(ctx.get(),&refs);if(!match)continue;
            gain=isoGain(itemData(ctx.get(),id));heif_image_handle* a=nullptr;checked(heif_context_get_image_handle(ctx.get(),mapId,&a));Handle aux(a,heif_image_handle_release);gainImage=decodeHandle(aux.get());map=heifRaster(gainImage.get());break;
        }
        if(gain.present)break;
    }
    if(!gain.present){
        const int filter=LIBHEIF_AUX_IMAGE_FILTER_OMIT_ALPHA|LIBHEIF_AUX_IMAGE_FILTER_OMIT_DEPTH;
        int count=heif_image_handle_get_number_of_auxiliary_images(handle.get(),filter);need(count>=0&&count<=16384,"invalid HEIF auxiliary count");
        std::vector<heif_item_id> ids(count);heif_image_handle_get_list_of_auxiliary_image_IDs(handle.get(),filter,ids.data(),count);
        for(auto id:ids){heif_image_handle* a=nullptr;checked(heif_image_handle_get_auxiliary_image_handle(handle.get(),id,&a));Handle aux(a,heif_image_handle_release);
            const char* type=nullptr;checked(heif_image_handle_get_auxiliary_type(aux.get(),&type));std::string t=type?type:"";heif_image_handle_release_auxiliary_type(aux.get(),&type);
            if(t=="urn:com:apple:photo:2020:aux:hdrgainmap"){
                auto hr=appleHeadroom(handle.get());if(!hr)hr=appleHeadroom(aux.get());need(hr.has_value(),"Apple HEIC gain map is missing HDR headroom metadata");
                gain.present=true;gain.apple=true;gain.headroom=*hr;gainImage=decodeHandle(aux.get());map=heifRaster(gainImage.get());break;
            }
            need(t.find("21496")==std::string::npos&&t.find("hdrgainmap")==std::string::npos,"unknown HEIF HDR gain map metadata");
        }
    }
    out=render(raster,gain.present?&map:nullptr,gain,edge);return true;
}
}

bool cicp_linear(std::vector<float>& rgb,int primaries,int transfer,std::string& error){
    try { Raster r;r.primaries=primaries;r.transfer=transfer;Color color(r);
        for(size_t i=0;i<rgb.size();i+=3){RGB v{rgb[i],rgb[i+1],rgb[i+2]};v=color.linear(v);std::copy(v.begin(),v.end(),rgb.data()+i);}
        for(size_t i=0;i<rgb.size();i+=3){RGB v{rgb[i],rgb[i+1],rgb[i+2]};v=color.srgb(v);std::copy(v.begin(),v.end(),rgb.data()+i);}
        for(float v:rgb)need(std::isfinite(v),"non-finite HDR PNG sample");return true;
    }catch(const std::exception& e){error=e.what();return false;}
}

bool heif_decode(const std::string& path,bool avif,int edge,LinearImage& out,std::string& error){
    try{return avif?decodeAvif(path,edge,out):decodeHeif(path,edge,out);}catch(const std::exception& e){error=e.what();return false;}
}
bool heif_probe(const std::string& path,bool avif,int& w,int& h,std::string& error){
    // Header-only: importing/probing must not decode a full-resolution image twice.
    try{
        if(avif){Owner<avifDecoder,avifDecoderDestroy> d(avifDecoderCreate(),avifDecoderDestroy);checked(avifDecoderSetIOFile(d.get(),path.c_str()));checked(avifDecoderParse(d.get()));
            const auto* im=d->image;avifCropRect crop{0,0,im->width,im->height};avifDiagnostics diag{};
            if(im->transformFlags&AVIF_TRANSFORM_CLAP)need(avifCropRectFromCleanApertureBox(&crop,&im->clap,im->width,im->height,&diag),"invalid AVIF aperture");
            w=int(crop.width);h=int(crop.height);if((im->transformFlags&AVIF_TRANSFORM_IROT)&&im->irot.angle%2)std::swap(w,h);
        }else{Context c(heif_context_alloc(),heif_context_free);checked(heif_context_read_from_file(c.get(),path.c_str(),nullptr));heif_image_handle* p=nullptr;checked(heif_context_get_primary_image_handle(c.get(),&p));Handle hd(p,heif_image_handle_release);w=heif_image_handle_get_width(p);h=heif_image_handle_get_height(p);}
        dimensions(w,h);return true;
    }catch(const std::exception&e){error=e.what();return false;}
}
}
