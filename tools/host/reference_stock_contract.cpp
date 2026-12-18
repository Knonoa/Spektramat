#include "lt_photo_preview.hpp"
#include "reference_stock.hpp"
#include "stock_lab.hpp"
#include "spectral_input.hpp"
#include <cstdio>
#include <fstream>

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    std::ifstream file(argv[1], std::ios::binary);
    std::vector<uint8_t> bytes((std::istreambuf_iterator<char>(file)), {});
    auto& ctx = spk::EngineContext::instance();
    if (bytes.empty() || !ctx.init(bytes.data(), bytes.size())) return 2;
    auto& data = ctx.data;
    int failures = 0;
    const float warm[] = {1,.6,.35, 1,.65,.42, 1,.8,.62};
    const float cool[] = {.35,.6,1, .42,.65,1, .62,.8,1};
    const auto a = spk::reference::estimate(data, warm);
    const auto b = spk::reference::estimate(data, cool);
    failures += !(a[64] > a[16] && b[64] < b[16]);
    auto p = lt::photo_preview_pointwise_params({});
    const auto base = p.film_stock;
    // Every negative offered by the UI should yield a valid profile, including
    // at the edges of the contrast and saturation controls.
    for (const auto& stock : data.films) {
        if (stock.positive || stock.cine || stock.bw) continue;
        const auto id = "ref:" + stock.stock;
        auto profile = spk::reference::derive(data, stock.stock, a, 1.f, 0.f, 1.f);
        for (float s : profile.sensitivity) failures += !(std::isfinite(s) && s >= 0);
        data.add_reference(id, std::move(profile));
        auto test = p;
        test.film_stock = id;
        spk::Engine check(data, ctx.cam16);
        std::string reason;
        lt::VideoLut proof;
        if (!lt::bake_photo_preview_lut(check, test, 17, proof, reason)) {
            ++failures;
            std::printf("%s: %s\n", id.c_str(), reason.c_str());
        }
        for (float v : proof.rgb) failures += !std::isfinite(v);
    }
    const auto* parent = data.film(base);
    data.add_reference("ref:warm", spk::reference::derive(data, base, a, .64f, .23f, 1.f));
    const auto* film = data.film("ref:warm");
    data.add_reference("ref:cool", spk::reference::derive(data, base, b, .64f, .23f, 1.f));
    failures += parent != data.film(base) || film != data.film("ref:warm");
    failures += film->sensitivity == parent->sensitivity || film->density_curves == parent->density_curves;
    failures += film->density_curves_layers == parent->density_curves_layers || !film->tc_lut.empty();
    for (int c = 0; c < 3; ++c) {
        double delta = 0;
        for (int w = 0; w < data.n_wl; ++w)
            delta += (film->sensitivity[3*w+c] - parent->sensitivity[3*w+c])*data.illuminants[film->ref_illu].values[w];
        failures += std::abs(delta) > 1e-5;
    }
    auto bad = a;
    bad[13] = NAN;
    try { spk::reference::derive(data, base, bad, .5f, .5f, 1.f); ++failures; } catch (const std::string&) {}
    const auto tc = spk::build_spectral_input(data, *film, {}).tc;
    failures += tc.empty() || tc == parent->tc_lut;
    std::string error;
    spk::Engine engine(data, ctx.cam16);
    const float scene[] = {.018f,.018f,.018f, .184f,.184f,.184f, .7f,.7f,.7f, .8f,.1f,.06f};
    auto render = [&](const std::string& id) {
        p.film_stock = id;
        std::array<float,12> output;
        output.fill(NAN);
        spk::TapFn tap = [&](const char* name,const float* r,const float* g,const float* b,int,int) {
            if (std::strcmp(name,"rgb_out_linear")) return;
            for (int i=0;i<4;++i) { output[3*i]=r[i]; output[3*i+1]=g[i]; output[3*i+2]=b[i]; }
        };
        if (!engine.render(scene,4,1,1,p,nullptr,error,nullptr,tap)) { std::printf("%s\n", error.c_str()); ++failures; }
        for (float v : output) failures += !std::isfinite(v);
        std::printf("%s %s grey: %.4f %.4f %.4f\n",p.spectral_input.method.c_str(),id.c_str(),output[3],output[4],output[5]);
        return output;
    };
    for (const auto method : {"hanatos2025", "mallett2019"}) {
        p.spectral_input.method = method;
        const auto original = render(base), amber = render("ref:warm"), blue = render("ref:cool");
        failures += !(amber[3] > blue[3] && amber[5] < blue[5]);
        failures += original != render(base) || amber != render("ref:warm");
    }
    p.spectral_input = {};
    // No global insertion for a trial response. Include a partial second strip.
    std::vector<float> points(3*16501, .44f);
    for (int i = 0; i < 60; ++i) points[i] = float(i)/59;
    auto expected = points, trial = points;
    failures += !data.film("ref:warm");
    p.film_stock = "ref:warm";
    spk::lab::evaluate(ctx, p, expected);
    p.film_stock = base;
    const auto draft = spk::reference::derive(data, base, a, .64f, .23f, 1.f);
    spk::lab::evaluate(ctx, p, trial, &draft);
    failures += trial != expected || data.film("@draft") != nullptr;
    failures += trial[60] != trial[trial.size()-3];
    spk::lab::evaluate(ctx, p, points);
    failures += expected == points;
    try { points[0] = NAN; spk::lab::evaluate(ctx, p, points); ++failures; } catch (const std::string&) {}
    p.film_stock = "ref:warm";
    lt::VideoLut cube;
    float grade[lt::kGradeFloats]; lt::neutral_grade(grade);
    failures += !lt::bake_photo_preview_lut(engine, p, 17, cube, error);
    failures += !lt::bake_preview_lut(engine, p, 17, cube, error);
    failures += !lt::bake_video_lut(engine, p, grade, 17, cube, error);
    if (!error.empty()) std::printf("%s\n", error.c_str());
    std::printf("REFERENCE_STOCK_FAILURES %d\n", failures);
    return failures ? 1 : 0;
}
