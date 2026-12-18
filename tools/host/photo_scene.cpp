// Host only. Pipe sampled float triplets to photo_scene.py; never save a frame.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>
#include <fcntl.h>
#include <io.h>
#include "engine_image.hpp"
#include "lt_photo_preview.hpp"
#include "color_spaces.hpp"

namespace {
constexpr int side = 128, count = side * side, edge = 1280;
using Floats = std::vector<float>;
struct Recipe { const char *film, *paper; bool scan = false; };
constexpr auto endura = "kodak_portra_endura";
constexpr Recipe stocks[] = {
    {"kodak_portra_400", endura}, {"kodak_gold_200", endura}, {"kodak_ektar_100", endura},
    {"fujifilm_pro_400h", endura}, {"kodak_vision3_500t", "kodak_2383"},
    {"kodak_ektachrome_100", endura, true}, {"fujifilm_velvia_100", endura, true},
    {"kodak_tri_x_400", "ilford_multigrade_iv_rc"}
};
void send(const Floats& v) {
    for (float f : v) if (!std::isfinite(f)) throw std::runtime_error("nonfinite sample");
    if (fwrite(v.data(), sizeof(float), v.size(), stdout) != v.size()) throw std::runtime_error("broken pipe");
}
void response(Floats& v) {
    send(v);  // linear, before any display clamp
    const std::string space = "sRGB";
    for (float& f : v) f = 255.f * spk::output_encode(std::clamp(f, 0.f, 1.f), space);
    send(v);  // continuous display codes, not rounded to bytes
}
Floats sample(const spk::android_io::LinearImage& image) {
    const int w = image.width, h = image.height;
    if (w < side || h < side || image.rgb.size() != size_t(w)*h*3) throw std::runtime_error("bad proxy dimensions");
    std::mt19937 rng(20261215);
    Floats rgb(count * 3);
    for (int y=0; y<side; ++y) for (int x=0; x<side; ++x) {
        const int x0=x*w/side, y0=y*h/side;
        const int u=x0 + rng()%((x+1)*w/side-x0);
        const int v=y0 + rng()%((y+1)*h/side-y0);
        std::copy_n(image.rgb.data()+3*(v*w+u), 3, rgb.data()+3*(y*side+x));
    }
    return rgb;
}
Floats exact(spk::Engine& engine, const spk::RenderParams& p, const Floats& input) {
    const auto q = lt::photo_preview_pointwise_params(p);
    if (q.use_spectral_lut || q.output_cctf_encoding || q.auto_exposure || q.print_exposure_compensation ||
        q.exposure_ev != 0 || q.output_color_space != "sRGB") throw std::runtime_error("changed pointwise contract");
    Floats result(input.size());
    const int height = int(input.size()/3/side);
    bool reached = false;
    const spk::TapFn tap = [&](const char* name,const float* r,const float* g,const float* b,int w,int h) {
        if (std::strcmp(name,"rgb_out_linear") || w != side || h != height) return;
        for (int i=0; i<w*h; ++i) {
            result[3*i]=r[i]; result[3*i+1]=g[i]; result[3*i+2]=b[i];
        }
        reached = true;
    };
    std::string error;
    if (!engine.render(input.data(),side,height,-1,q,nullptr,error,nullptr,tap) || !reached)
        throw std::runtime_error("missing exact response: "+error);
    return result;
}
} // namespace

int main(int argc, char** argv) try {
    if (argc < 4 || _isatty(_fileno(stdout)) || _setmode(_fileno(stdout),_O_BINARY) == -1)
        throw std::runtime_error("run with photo_scene.py");
    std::ifstream file(argv[1],std::ios::binary);
    const std::vector<uint8_t> bin((std::istreambuf_iterator<char>(file)),{});
    auto& ctx = spk::EngineContext::instance();
    if (bin.empty() || !ctx.init(bin.data(),bin.size())) throw std::runtime_error("bad engine.bin");
    const bool expanded = std::string(argv[2]) == "expanded";
    Floats input;
    for (int i=3; i<argc; ++i) {
        spk::android_io::LinearImage image;
        std::string error;
        if (!spk::android_io::decode_linear(argv[i],edge,image,error)) {
            fprintf(stderr,"decode error %d: %s\n",i-3,error.c_str());
            printf("SKIP %d decode-error\n",i-3); continue;
        }
        if (image.preview_only || (std::strcmp(image.developer,"builtin") && std::strcmp(image.developer,"libraw"))) {
            printf("SKIP %d %s\n",i-3,image.preview_only ? "embedded-preview" : "not-sensor"); continue;
        }
        const auto points = sample(image);
        printf("SCENE %d %s %d %d %d\n",i-3,image.developer,image.width,image.height,count);
        send(points);
        input.insert(input.end(),points.begin(),points.end());
    }
    if (input.empty()) throw std::runtime_error("no sensor samples");
    for (const auto& recipe : stocks) {
        spk::RenderParams p;
        p.film_stock=recipe.film; p.print_stock=recipe.paper; p.scan_film=recipe.scan;
        p.scanner_white_correction=p.scanner_full_white_extension=expanded;
        p.scanner_white_level=expanded ? 1.f : .98f;
        auto film=ctx.data.film(p.film_stock);
        if (!film || film->positive!=p.scan_film || !ctx.data.paper(p.print_stock)) throw std::runtime_error("bad recipe: "+p.film_stock);
        printf("STOCK %s %s %s\n",recipe.film,recipe.paper,recipe.scan ? "scan" : "print");
        spk::Engine reference(ctx.data,ctx.cam16);
        auto result=exact(reference,p,input);
        response(result);
        for (int size : {33,65}) {
            spk::Engine baker(ctx.data,ctx.cam16);
            lt::VideoLut cube; std::string error;
            if (!lt::bake_photo_preview_lut(baker,p,size,cube,error)) throw std::runtime_error(error);
            for (size_t j=0; j<input.size(); j+=3) lt::sample_photo_preview_lut(cube,&input[j],&result[j]);
            printf("CUBE %d\n",size);
            response(result);
        }
    }
    puts("DONE");
    return 0;
} catch (const std::exception& e) { fprintf(stderr,"photo_scene: %s\n",e.what()); return 1; }
  catch (const std::string& e) { fprintf(stderr,"photo_scene: %s\n",e.c_str()); return 1; }

// The host raster target omits heif_decode.cpp. Only the PNG cICP branch
// of raster_precision.cpp needs this symbol. Fail closed if ever reached.
namespace spk::android_io {
bool cicp_linear(std::vector<float>&, int, int, std::string&) {
    throw std::runtime_error("unexpected PNG cICP in RAW-only fixture");
}
}
