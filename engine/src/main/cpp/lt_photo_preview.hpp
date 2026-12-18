// Workbench-only float proxy cube. Export never samples it.
#pragma once
#include "lt_preview.hpp"

namespace lt {
// photo-signed-log-v2. Piecewise linear in log stops; coordinates below
// are *intervals of a 33-cube*, not indices into a specific LUT. The 65-cube
// subdivides exactly the same grid. Zero and SDR white land on nodes 8 and 23.
// Keep both signed tails (~ +/-260) for negative RAW channels and manual EV.
// See PhotoPreviewLut.SHAPER_GLSL for the matching highp GPU transform.
constexpr float kPhotoPreviewShaperScale = 63.f;
inline float photo_preview_shape(float linear) {
    const float t = std::log2(1.f + kPhotoPreviewShaperScale * std::abs(linear));
    if (linear < 0.f) {
        const float offset = t <= 5.f ? t * (6.f/5.f) : 6.f + (t - 5.f) * (2.f/9.f);
        return (8.f - offset) / 32.f;
    }
    const float offset = t <= 6.f ? t * 2.5f :
                         t <= 11.f ? 15.f + (t - 6.f) * (7.f/5.f) : 22.f + (t - 11.f) * (2.f/3.f);
    return (8.f + offset) / 32.f;
}
inline float photo_preview_unshape(float coordinate) {
    const float offset = coordinate * 32.f - 8.f;
    const float t = offset < -6.f ? 5.f + (-offset - 6.f) * 4.5f :
                    offset < 0.f ? -offset * (5.f/6.f) :
                    offset <= 15.f ? offset * .4f :
                    offset <= 22.f ? 6.f + (offset - 15.f) * (5.f/7.f) : 11.f + (offset - 22.f) * 1.5f;
    return std::copysign((std::exp2(t) - 1.f) / kPhotoPreviewShaperScale, offset);
}

inline spk::RenderParams photo_preview_pointwise_params(spk::RenderParams p) {
    // Keep the material's reference black/white and full-white product mode.
    // Camera/video canonicalization intentionally disables those and cannot
    // be used here. Only effects needing neighbours/randomness are omitted.
    p.use_spectral_lut = false;
    p.auto_exposure = false;
    p.print_exposure_compensation = false;
    p.exposure_preapplied = false;
    p.exposure_ev = 0;
    p.halation_active = false;
    p.halation.boost_ev = 0;
    p.camera_lens_blur_um = 0;
    p.camera_diffusion.active = p.enlarger_diffusion.active = false;
    p.dir.diffusion_um = p.dir.tail_um = 0;
    p.grain_active = p.glare_active = p.unsharp_mask = false;
    p.scanner_lens_blur = 0;
    p.overscan.active = p.date.active = false;
    p.output_cctf_encoding = false;
    return p;
}

inline void sample_photo_preview_lut(const VideoLut& lut, const float linear[3], float out[3]) {
    int base[3]; float f[3];
    for (int c = 0; c < 3; ++c) {
        const float x = photo_preview_shape(linear[c]) * (lut.size - 1);
        base[c] = std::clamp((int)std::floor(x), 0, lut.size - 2);
        f[c] = x - base[c]; out[c] = 0;
    }
    for (int r = 0; r < 2; ++r) for (int g = 0; g < 2; ++g) for (int b = 0; b < 2; ++b) {
        const float weight = (r ? f[0] : 1-f[0]) * (g ? f[1] : 1-f[1]) * (b ? f[2] : 1-f[2]);
        const size_t at = ((size_t)(base[0]+r)*lut.size*lut.size + (base[1]+g)*lut.size + base[2]+b)*3;
        for (int c = 0; c < 3; ++c) out[c] += weight * lut.rgb[at+c];
    }
}

inline bool bake_photo_preview_lut(spk::Engine& engine, const spk::RenderParams& params,
                                   int size, VideoLut& out, std::string& error) {
    if (size < 17 || size > 129) { error = "photo preview cube size must be 17..129"; return false; }
    VideoLut result; result.size = size;
    result.rgb.resize((size_t)size * size * size * 3);
    constexpr int slab_depth = 4;
    std::vector<float> input((size_t)slab_depth * size * size * 3);
    engine.drop_caches();
    for (int start = 0; start < size; start += slab_depth) {
        const int depth = std::min(slab_depth, size-start);
        const size_t count = (size_t)depth * size * size;
        for (int r = 0; r < depth; ++r) for (int g = 0; g < size; ++g) for (int b = 0; b < size; ++b) {
            const size_t at = ((size_t)r * size*size + g*size + b)*3;
            input[at] = photo_preview_unshape(float(start+r)/(size-1));
            input[at+1] = photo_preview_unshape(float(g)/(size-1));
            input[at+2] = photo_preview_unshape(float(b)/(size-1));
        }
        bool reached = false;
        const spk::TapFn tap = [&](const char* name, const float* r, const float* g, const float* b, int w, int h) {
            if (std::strcmp(name, "rgb_out_linear") || (size_t)w*h != count) return;
            const size_t offset = (size_t)start * size*size;
            for (size_t i = 0; i < count; ++i) {
                result.rgb[3*(offset+i)] = r[i]; result.rgb[3*(offset+i)+1] = g[i]; result.rgb[3*(offset+i)+2] = b[i];
            }
            reached = true;
        };
        if (!engine.render(input.data(), size, size*depth, -1, photo_preview_pointwise_params(params),
                           nullptr, error, nullptr, tap) || !reached) {
            engine.drop_caches();
            if (error.empty()) error = "photo preview did not reach complete engine output";
            return false;
        }
    }
    engine.drop_caches();
    for (float v : result.rgb) if (!std::isfinite(v)) { error = "non-finite photo preview cube"; return false; }
    out = std::move(result);
    return true;
}

// The same cube for a stock that is a colour table: `point` takes one node of
// the signed-log grid, graded scene-linear, to linear output RGB. The scene
// grade and manual EV stay on the GPU, before the cube, as for any stock.
inline bool bake_photo_preview_cube_from_point(int size, const PointFn& point, VideoLut& out, std::string& error) {
    if (size < 17 || size > 129) { error = "photo preview cube size must be 17..129"; return false; }
    VideoLut result;
    result.size = size;
    result.rgb.resize((size_t)size * size * size * 3);
    for (int r = 0; r < size; ++r)
        for (int g = 0; g < size; ++g)
            for (int b = 0; b < size; ++b) {
                const size_t i = ((size_t)r * size * size + (size_t)g * size + b) * 3;
                const float in[3] = {photo_preview_unshape(float(r)/(size-1)), photo_preview_unshape(float(g)/(size-1)),
                                     photo_preview_unshape(float(b)/(size-1))};
                point(in, &result.rgb[i]);
            }
    for (float v : result.rgb)
        if (!std::isfinite(v)) { error = "non-finite photo preview cube"; return false; }
    out = std::move(result);
    return true;
}
} // namespace lt
