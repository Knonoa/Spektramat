#include "lt_photo_preview.hpp"
#include "reference_stock.hpp"
#include "stock_lab.hpp"
#include <cstdio>
#include <fstream>
#include <cmath>
#define API extern "C" __declspec(dllexport) int
#define FAIL catch(const std::string& e){std::fprintf(stderr,"ML engine: %s\n",e.c_str());return -1;}catch(const std::exception& e){std::fprintf(stderr,"ML engine: %s\n",e.what());return -2;}catch(...){return -3;}
API start(const char* path) try {
    spk::export_worker_limit.store(1);
    std::ifstream file(path, std::ios::binary);
    std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(file)), {});
    auto& ctx = spk::EngineContext::instance();
    if(bytes.empty() || !ctx.init(bytes.data(),bytes.size())) return 2;
    spk::RenderParams p;
    if(p.film_stock!="kodak_portra_400" || p.print_stock!="kodak_portra_endura" || p.scan_film) return 3;
    return 0;
} FAIL
static spk::reference::Spectra curves(const float* p) {
    float rgb[9];
    for (int z=0;z<3;++z){
        double r=std::exp(double(p[z*2])), b=std::exp(double(p[z*2+1])), m=std::max({1.,r,b});
        rgb[3*z]=float(r/m); rgb[3*z+1]=float(1./m); rgb[3*z+2]=float(b/m);
    }
    return spk::reference::estimate(spk::EngineContext::instance().data,rgb);
}
API bands(const float* p,float* dst) try { auto s=curves(p); std::copy(s.begin(),s.end(),dst); return 0; } FAIL
API render(const float* p, float* rgb, int n, float strength) try {
    auto& ctx=spk::EngineContext::instance(); spk::RenderParams rp;
    std::vector<float> pts(rgb,rgb+3*n);
    if(p){
        auto c=std::clamp(float(.64+p[6]),0.f,1.f), ch=std::clamp(float(.23+p[7]),0.f,1.f);
        auto draft=spk::reference::derive(ctx.data,rp.film_stock,curves(p),c,ch,strength,p[8]);
        spk::lab::evaluate(ctx,rp,pts,&draft);
    } else spk::lab::evaluate(ctx,rp,pts);
    std::copy(pts.begin(),pts.end(),rgb); return 0;
} FAIL
