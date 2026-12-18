// lut_texture_finish.hpp -- the optional physical finish after a LUT.
//
// This is deliberately separate from the LUT sampler.  A LUT remains a colour
// transform; this block supplies only the spatial/density qualities that a
// print can add after that transform.  It is disabled by default so the old
// LUT route (including its sidecar grain) remains byte-for-byte compatible.
#pragma once

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <functional>
#include <vector>

#include "filters.hpp"
#include "lut_stock.hpp"
#include "parallel.hpp"
#include "spektra_engine.hpp"

namespace spk::lut {

// PrintOrder's original 16 floats or a complete four-float extension. Never
// read the optional tail on old orders, even when scratch storage is reused.
inline constexpr int kLegacyLookFloats = 16, kLookFloats = 20, kLookIntensity = 15;
inline bool decode_look(const float* look, int count, LutTextureParams& texture) {
    texture = {};
    if (!look || (count != kLegacyLookFloats && count != kLookFloats)) return false;
    for (int i = 0; i < count; ++i) if (!std::isfinite(look[i])) return false;
    if (look[kLookIntensity] < 0.f || look[kLookIntensity] > 2.f) return false;
    if (count == kLegacyLookFloats) return true;
    if ((look[16] != 0.f && look[16] != 1.f) || look[17] < 0.f || look[17] > 2.f ||
        look[18] < 0.f || look[18] > 2.f || look[19] < 0.f || look[19] > 1.f) return false;
    if (look[16] == 1.f) texture = {true, look[17], look[18], look[19]};
    return true;
}

inline float texture_luma(float r, float g, float b) {
    return 0.2126f * r + 0.7152f * g + 0.0722f * b;
}

inline float texture_smoothstep(float edge0, float edge1, float x) {
    const float t = std::clamp((x - edge0) / (edge1 - edge0), 0.0f, 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

// The LUT has already made the colour.  This only compresses the density
// around the toe and shoulder, with the same multiplier applied to RGB so a
// neutral patch remains neutral and no second colour transform is introduced.
inline void apply_paper_softness(float* const planes[3], int w, int h, float amount,
                                 const std::function<bool()>& cancel, std::atomic<bool>& stopped) {
    if (!(amount > 0.0f)) return;
    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel && cancel()) { stopped.store(true); return; }
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const float l = texture_luma(planes[0][i], planes[1][i], planes[2][i]);
            if (!(l > 0.0f) || !std::isfinite(l)) continue;
            const float x = std::clamp(l, 0.0f, 1.0f);
            // Small toe lift and shoulder compression.  x*(1-x) keeps exact
            // black/white boundaries fixed and avoids halos at the gamut edge.
            const float toe = 0.055f * amount * x * (1.0f - x) *
                              (1.0f - texture_smoothstep(0.10f, 0.48f, x));
            const float shoulder = 0.055f * amount * x * (1.0f - x) *
                                  texture_smoothstep(0.52f, 0.90f, x);
            const float target = std::max(0.0f, l + toe - shoulder);
            const float scale = target / l;
            for (int c = 0; c < 3; ++c) planes[c][i] *= scale;
        }
    });
}

// External files, including Hald and 3DL, need not have a monochrome sidecar.
// Test the output grid once on load, not the photograph (a neutral scene can
// still be processed by a colour stock). A 1D curve is channel-separable.
inline bool neutral_output_grid(const Cube& cube) {
    if (cube.size < 2 || cube.rgb.empty()) return false;
    for (size_t i = 0; i + 2 < cube.rgb.size(); i += 3)
        if (cube.rgb[i] != cube.rgb[i+1] || cube.rgb[i] != cube.rgb[i+2]) return false;
    return true;
}

// A one-plane highlight field keeps the extra peak memory bounded.  The field
// is blurred in place, then compared with its unblurred value reconstructed
// from the input.  Thus a flat grey/white field does not turn warmer; only the
// excess on the dark side of a highlight edge is added.
inline void apply_texture_halation(float* const planes[3], int w, int h, float film_mm,
                                float amount, bool monochrome, const std::function<bool()>& cancel,
                                std::atomic<bool>& stopped) {
    if (!(amount > 0.0f)) return;
    const size_t count = (size_t)w * h;
    std::vector<float> highlight(count, 0.0f);
    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel && cancel()) { stopped.store(true); return; }
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const float l = std::max(0.0f, texture_luma(planes[0][i], planes[1][i], planes[2][i]));
            const float knee = texture_smoothstep(0.56f, 0.98f, std::clamp(l, 0.0f, 1.0f));
            highlight[i] = std::clamp(l, 0.0f, 1.0f) * knee;
        }
    });
    if (stopped.load()) return;

    // 65 um is the same first halation scale used by the spectral defaults.
    // Convert it to pixels from the selected frame format, not from the proxy
    // size alone, so a 35 mm and a 6x7 picture keep the same physical feel.
    const float edge = (float)std::max(w, h);
    const float pixel_um = film_mm > 0.0f ? film_mm * 1000.0f / edge : 65.0f;
    const float sigma = std::clamp(65.0f / std::max(pixel_um, 1e-3f), 0.75f, 64.0f);
    // gaussian_blur_plane is in-place safe for both its FIR and recursive
    // paths; avoiding a second full-size plane matters for large exports.
    spk::gaussian_blur_plane(highlight.data(), highlight.data(), w, h, sigma);
    if (cancel && cancel()) { stopped.store(true); return; }

    // Warm spill in linear RGB.  A headroom factor keeps a clipped white from
    // becoming brighter, while dark neighbours receive the spatial colour.
    const float warm[3] = {1.0f, 0.53f, 0.18f};
    const float neutral = texture_luma(warm[0], warm[1], warm[2]);
    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel && cancel()) { stopped.store(true); return; }
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const float original = std::clamp(texture_luma(planes[0][i], planes[1][i], planes[2][i]), 0.0f, 1.0f);
            const float knee = texture_smoothstep(0.56f, 0.98f, original);
            const float local_highlight = original * knee;
            const float excess = std::max(0.0f, highlight[i] - local_highlight);
            if (excess <= 1e-6f) continue;  // ignore FIR roundoff on uniform light grey
            const float max_rgb = std::max({planes[0][i], planes[1][i], planes[2][i]});
            const float headroom = std::clamp(1.0f - max_rgb, 0.0f, 1.0f);
            const float strength = 0.18f * amount * headroom;
            for (int c = 0; c < 3; ++c) planes[c][i] += excess * (monochrome ? neutral : warm[c]) * strength;
        }
    });
}

// Use one seed-stable field for all LUTs, regardless of sidecar colour or
// monochrome tags. A common non-negative multiplier preserves RGB ratios.
inline bool apply_texture_grain(float* const planes[3], int w, int h, float film_mm,
                                float amount, uint64_t seed, const std::function<bool()>& cancel,
                                std::atomic<bool>& stopped) {
    if (!(amount > 0.0f)) return true;
    const size_t count = (size_t)w * h;
    std::vector<float> shared(count, 0.0f);
    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel && cancel()) { stopped.store(true); return; }
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const uint64_t key = seed * 0x9e3779b97f4a7c15ULL + i;
            shared[i] = grain_bell(key, seed, 0x8c3c010cb3f4a7d1ULL);
        }
    });
    if (stopped.load()) return false;
    const float edge = (float)std::max(w, h);
    const float per_mm = edge / (film_mm > 0.0f ? film_mm : 35.0f);
    const float sigma = std::clamp(0.95f * per_mm / (3000.0f / 35.0f), 0.0f, 6.0f);
    if (sigma >= 0.35f) spk::lut::grain_blur(shared, w, h, sigma);
    if (cancel && cancel()) return false;

    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel && cancel()) { stopped.store(true); return; }
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const float light = texture_luma(planes[0][i], planes[1][i], planes[2][i]);
            const float reach = light > 0.0f && light < 1.0f ? 4.0f * light * (1.0f - light) : 0.0f;
            const float scale = std::max(0.f, 1.f + .16f * amount * reach * shared[i]);
            for (int c = 0; c < 3; ++c) planes[c][i] *= scale;
        }
    });
    return !stopped.load();
}

// Apply the optional post-LUT texture in physical order: highlight spill,
// paper density response, then grain.  All operations are linear-light and
// hue-preserving except for the intentional warm halation term.
inline bool apply_texture_finish(const Cube& cube, const RenderParams& order, float* const planes[3],
                                 int w, int h, float film_mm, const CancelFn& cancel) {
    const auto& p = order.lut_texture;
    if (!p.enabled) {
        return !order.grain_active || apply_grain(cube.grain, order.grain_amount, order.film_format_mm,
                                                 std::max(w, h), order.seed, planes, w, h, cancel);
    }
    if (!p.active() || w <= 0 || h <= 0) return true;
    if (cancel && cancel()) return false;
    std::atomic<bool> stopped{false};
    apply_texture_halation(planes, w, h, film_mm, p.halation, cube.monochrome, cancel, stopped);
    if (stopped.load()) return false;
    apply_paper_softness(planes, w, h, p.paper, cancel, stopped);
    if (stopped.load()) return false;
    return apply_texture_grain(planes, w, h, film_mm, p.grain, order.seed, cancel, stopped);
}

}  // namespace spk::lut
