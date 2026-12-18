// Reference stocks are a constrained variation of a measured colour negative,
// not a recovery of a physical emulsion or illuminant from RGB photographs.
#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include "engine_data.hpp"

namespace spk::reference {
constexpr int bands = 81;
using Spectra = std::array<float, bands * 3>; // shadows, midtones, highlights

// Linear sRGB primaries -> a metameric relative reflectance. Each zone is
// peak-normalized: lighting level is handled independently by the tone model.
inline Spectra estimate(const EngineData& data, const float rgb[9]) {
    if (data.n_wl != bands || data.mallett_basis.size() != 3 * bands)
        throw std::string("missing spectral basis");
    Spectra result{};
    for (int z = 0; z < 3; ++z) {
        auto out = result.begin() + z * bands;
        for (int c = 0; c < 3; ++c) {
            const float v = rgb[3*z+c];
            if (!std::isfinite(v) || v < 0 || v > 1) throw std::string("invalid reference colour");
            for (int w = 0; w < bands; ++w) out[w] += v * data.mallett_basis[3*w+c];
        }
        const float peak = *std::max_element(out, out + bands);
        if (!(peak > 0)) throw std::string("empty reference zone");
        for (int w = 0; w < bands; ++w) out[w] = std::clamp(out[w] / peak, 0.f, 1.f);
    }
    return result;
}

inline FilmProfile derive(const EngineData& data, const std::string& base, const Spectra& spectra,
                          float contrast, float chroma, float strength, float bias_ev = 0) {
    const auto* source = data.film(base);
    auto unit = [](float v) { return std::isfinite(v) && v >= 0 && v <= 1; };
    if (!source || base.starts_with("ref:") || source->positive || source->bw || source->cine ||
        data.n_wl != bands || source->sensitivity.size() != bands*3 || !unit(contrast) ||
        !unit(chroma) || !unit(strength) || !std::isfinite(bias_ev) || std::abs(bias_ev) > 1.5f || !std::all_of(spectra.begin(), spectra.end(), unit))
        throw std::string("invalid reference profile");
    FilmProfile film = *source;
    // Re-integrate the default Hanatos table on demand, exactly as for a
    // non-default UV/IR filter. Never sample the parent's pre-baked response.
    std::vector<float>().swap(film.tc_lut);
    const auto& light = data.illuminants[film.ref_illu].values;
    double white[3]{}, response[3][3]{}, tint[3][3]{};
    for (int w = 0; w < bands; ++w) for (int c = 0; c < 3; ++c) {
        const double weight = source->sensitivity[3*w+c] * light[w];
        white[c] += weight;
        for (int z = 0; z < 3; ++z) response[z][c] += weight * spectra[z*bands+w];
    }
    for (int z = 0; z < 3; ++z) {
        double mean = 0;
        for (int c = 0; c < 3; ++c) {
            if (!(white[c] > 0)) throw std::string("invalid reference sensitivity");
            response[z][c] /= white[c];
            mean += response[z][c]/3;
        }
        if (!(mean > 0)) throw std::string("empty reference spectrum");
        for (int c = 0; c < 3; ++c)
            tint[z][c] = .19 * std::tanh(1.65 * (response[z][c] / mean - 1));
    }
    // Tilt the spectral passbands and vary channel separation. Preserve the
    // integrated white response of each layer: hue bias is fitted below.
    const double mix = std::clamp((.23 - chroma) * 1.45, -.14, .32);
    double total[3]{};
    for (int w = 0; w < bands; ++w) {
        double average = 0;
        for (int c = 0; c < 3; ++c) average += source->sensitivity[3*w+c] / white[c] / 3;
        const double shape = .25*spectra[w] + .5*spectra[bands+w] + .25*spectra[2*bands+w];
        for (int c = 0; c < 3; ++c) {
            const double old = source->sensitivity[3*w+c];
            const double shifted = std::max(old*.1, old + mix*(average*white[c] - old)) * (.55 + .9*shape);
            film.sensitivity[3*w+c] = (float)shifted;
            total[c] += shifted * light[w];
        }
    }
    for (int i = 0; i < bands*3; ++i) {
        const double adjusted = film.sensitivity[i] * white[i%3] / total[i%3];
        film.sensitivity[i] = (float)std::lerp((double)source->sensitivity[i], adjusted, (double)strength);
    }
    // Warp log exposure, not output RGB. Use the same monotone input mapping
    // for the three grain sublayers and their composite characteristic curve.
    const auto& x = source->log_exposure;
    const double slope = 1.0 + strength * std::clamp((contrast - .64)*.46, -.18, .15);
    for (size_t i = 0; i < x.size(); ++i) for (int c = 0; c < 3; ++c) {
        const double zone = std::clamp(1.0 + x[i]/.95, 0., 2.);
        const int z = std::min((int)zone, 1);
        const double bias = std::lerp(tint[z][c], tint[z+1][c], zone-z);
        const double at = std::clamp(x[i]*slope + strength*(bias + .30102999566*bias_ev), (double)x.front(), (double)x.back());
        const auto hi = std::clamp<size_t>(std::lower_bound(x.begin(), x.end(), at)-x.begin(), 1, x.size()-1);
        const double f = (at-x[hi-1]) / (x[hi]-x[hi-1]);
        auto sample = [&](const std::vector<float>& v, int stride, int offset) {
            return (float)std::lerp((double)v[(hi-1)*stride+offset], (double)v[hi*stride+offset], f);
        };
        film.density_curves[i*3+c] = sample(source->density_curves, 3, c);
        for (int l = 0; l < 3; ++l)
            film.density_curves_layers[i*9+l*3+c] = sample(source->density_curves_layers, 9, l*3+c);
    }
    return film;
}
} // namespace spk::reference
