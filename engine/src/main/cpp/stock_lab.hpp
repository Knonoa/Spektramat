#pragma once
#include "lt_photo_preview.hpp"
#include "lut_stock.hpp"

namespace spk::lab {
// Standard display sRGB -> sRGB. Never sample the signed-log preview cube:
// trace each requested point through the exact, non-spatial photo stages.
inline void evaluate(EngineContext& ctx, RenderParams p, std::vector<float>& rgb,
                     const FilmProfile* draft = nullptr, const lut::Cube* table = nullptr) {
    if (rgb.empty() || rgb.size()%3 || (table && draft)) throw std::string("invalid lab points");
    for (float v : rgb) if (!std::isfinite(v) || v < 0 || v > 1) throw std::string("invalid sRGB input");
    if (table) {
        for (size_t i=0; i<rgb.size(); i+=3) lut::sample(*table, &rgb[i], &rgb[i]);
    } else {
        p = lt::photo_preview_pointwise_params(p);
        p.output_color_space = "sRGB";
        if (draft) p.film_stock = "@draft";
        auto engine = draft ? std::make_unique<Engine>(ctx.data, ctx.cam16, *draft)
                            : std::make_unique<Engine>(ctx.data, ctx.cam16);
        // Padded strips bound peak scratch space, independent of LUT resolution.
        constexpr int width = 128, block = width*128;
        std::vector<float> input(block*3);
        for (size_t start=0; start<rgb.size()/3; start+=block) {
            int count = (int)std::min<size_t>(block, rgb.size()/3-start);
            for (int i=0; i<count*3; ++i) input[i] = output_decode(rgb[start*3+i], "sRGB");
            bool reached = false;
            TapFn tap = [&](const char* name, const float* r, const float* g, const float* b, int w, int h) {
                if (std::strcmp(name,"rgb_out_linear") || w*h < count) return;
                for (int i=0; i<count; ++i) {
                    auto* dst = &rgb[3*(start+i)];
                    dst[0] = output_encode(r[i],"sRGB"); dst[1] = output_encode(g[i],"sRGB"); dst[2] = output_encode(b[i],"sRGB");
                }
                reached = true;
            };
            std::string reason;
            if (!engine->render(input.data(), width, (count+width-1)/width, -1, p, nullptr, reason, nullptr, tap) || !reached)
                throw reason.empty() ? std::string("missing stock response") : reason;
        }
    }
    for (float& v : rgb) {
        if (!std::isfinite(v)) throw std::string("nonfinite stock response");
        v = std::clamp(v, 0.f, 1.f);
    }
}
} // namespace spk::lab
