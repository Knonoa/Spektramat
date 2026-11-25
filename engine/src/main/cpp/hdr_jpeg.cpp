#include "hdr_jpeg.hpp"

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <vector>

#include "image_orientation.hpp"
#include "lcms2.h"
#include "parallel.hpp"
#include "turbojpeg.h"
#include "ultrahdr/gainmapmath.h"
#include "ultrahdr/icc.h"
#include "ultrahdr_api.h"

namespace spk::android_io {
namespace {
using Bytes = std::vector<uint8_t>;
using ultrahdr::Color;
using Decoder = std::unique_ptr<uhdr_codec_private_t, decltype(&uhdr_release_decoder)>;
using Jpeg = std::unique_ptr<void, decltype(&tj3Destroy)>;

bool uhdr_ok(const uhdr_error_info_t& status, std::string& error) {
    if (status.error_code == UHDR_CODEC_OK) return true;
    error = status.has_detail ? status.detail : "invalid Ultra HDR JPEG";
    return false;
}

bool open_hdr(const std::string& path, Decoder& decoder, int& w, int& h, int& orientation,
              std::string& error) {
    std::unique_ptr<std::FILE, decltype(&std::fclose)> file(std::fopen(path.c_str(), "rb"), std::fclose);
    if (!file || std::fseek(file.get(), 0, SEEK_END) != 0) { error = "cannot open HDR JPEG"; return false; }
    const auto length = std::ftell(file.get());
    if (length <= 0 || length > 256 * 1024 * 1024 || std::fseek(file.get(), 0, SEEK_SET) != 0) {
        error = "invalid HDR JPEG file size";
        return false;
    }
    Bytes bytes(static_cast<size_t>(length));
    if (std::fread(bytes.data(), 1, bytes.size(), file.get()) != bytes.size()) {
        error = "truncated HDR JPEG";
        return false;
    }
    orientation = image_orientation(bytes.data(), bytes.size()).value;
    uhdr_compressed_image_t src{bytes.data(), bytes.size(), bytes.size(), UHDR_CG_UNSPECIFIED,
                                UHDR_CT_UNSPECIFIED, UHDR_CR_UNSPECIFIED};
    if (!decoder) { error = "could not allocate Ultra HDR decoder"; return false; }
    // set_image copies the compressed data. Release our copy before extracting the JPEGs.
    if (!uhdr_ok(uhdr_dec_set_image(decoder.get(), &src), error)) return false;
    Bytes().swap(bytes);
    if (!uhdr_ok(uhdr_dec_probe(decoder.get()), error)) return false;
    w = uhdr_dec_get_image_width(decoder.get());
    h = uhdr_dec_get_image_height(decoder.get());
    if (w <= 0 || h <= 0 || uhdr_dec_get_gainmap_width(decoder.get()) <= 0 ||
        uhdr_dec_get_gainmap_height(decoder.get()) <= 0) {
        error = "HDR JPEG has no usable gain map";
        return false;
    }
    return true;
}

struct Raster {
    int w = 0, h = 0, channels = 0;
    uhdr_color_gamut_t gamut = UHDR_CG_UNSPECIFIED;
    Bytes bytes;
    std::array<std::array<float, 256>, 3> linear{};
};

// The TurboJPEG ICC getter returns an error even for a valid JPEG without an ICC.
// Distinguish that case from a corrupt or incomplete profile before calling it.
bool declares_icc(const uint8_t* data, size_t size) {
    for (size_t pos = 2; pos < size && data[pos++] == 0xff;) {
        while (pos < size && data[pos] == 0xff) ++pos;
        if (pos == size) break;
        const int marker = data[pos++];
        if (marker == 0xda || marker == 0xd9) break;
        if (marker == 1 || (marker >= 0xd0 && marker <= 0xd7)) continue;
        if (size - pos < 2) break;
        const size_t length = (size_t)data[pos] << 8 | data[pos + 1];
        if (length < 2 || length > size - pos) break;
        if (marker == 0xe2 && length >= 14 && std::memcmp(data + pos + 2, "ICC_PROFILE", 12) == 0) return true;
        pos += length;
    }
    return false;
}

bool read_jpeg(const uhdr_mem_block_t* src, int edge, bool gain, bool use_icc,
               Raster& raster, std::string& error) {
    Jpeg jpeg(tj3Init(TJINIT_DECOMPRESS), tj3Destroy);
    if (!jpeg || !src || !src->data || src->data_sz == 0) { error = "HDR JPEG image missing"; return false; }
    const auto* data = static_cast<const uint8_t*>(src->data);
    const auto handle = jpeg.get();
    auto failed = [&] { error = tj3GetErrorStr(handle); return false; };
    if (tj3Set(handle, TJPARAM_STOPONWARNING, 1) < 0 || tj3Set(handle, TJPARAM_SAVEMARKERS, 2) < 0 ||
        tj3DecompressHeader(handle, data, src->data_sz) < 0) return failed();
    const int w = tj3Get(handle, TJPARAM_JPEGWIDTH), h = tj3Get(handle, TJPARAM_JPEGHEIGHT);
    const int cs = tj3Get(handle, TJPARAM_COLORSPACE);
    if (w <= 0 || h <= 0 || tj3Get(handle, TJPARAM_PRECISION) != 8 ||
        (cs != TJCS_GRAY && cs != TJCS_RGB && cs != TJCS_YCbCr)) {
        error = "unsupported HDR JPEG component layout";
        return false;
    }

    if (!gain) for (auto& channel : raster.linear) {
        for (int i = 0; i < 256; ++i) channel[i] = ultrahdr::srgbInvOetf(i / 255.0f);
    }
    if (use_icc && declares_icc(data, src->data_sz)) {
        unsigned char* profile = nullptr;
        size_t size = 0;
        if (tj3GetICCProfile(handle, &profile, &size) < 0) return failed();
        std::unique_ptr<unsigned char, decltype(&tj3Free)> icc(profile, tj3Free);
        if (!icc || size == 0 || size > 16 * 1024 * 1024) { error = "unreadable HDR JPEG ICC profile"; return false; }
        // The upstream gamut reader takes an ICC APP2 payload, not a bare ICC profile.
        Bytes app2{'I','C','C','_','P','R','O','F','I','L','E',0,1,1};
        app2.insert(app2.end(), icc.get(), icc.get() + size);
        raster.gamut = ultrahdr::IccHelper::readIccColorGamut(app2.data(), app2.size());
        if (raster.gamut == UHDR_CG_UNSPECIFIED) { error = "unsupported HDR JPEG ICC gamut"; return false; }
        if (!gain) {
            // Inverse the embedded RGB transfer in its own primaries. Applying an
            // sRGB curve to every profile can change the gain and the shadows.
            std::unique_ptr<void, decltype(&cmsCloseProfile)> cms(
                cmsOpenProfileFromMem(icc.get(), static_cast<cmsUInt32Number>(size)),
                cmsCloseProfile);
            if (!cms || cmsGetColorSpace(cms.get()) != cmsSigRgbData || !cmsIsMatrixShaper(cms.get())) {
                error = "unsupported HDR JPEG ICC transfer";
                return false;
            }
            constexpr cmsTagSignature tags[] = {cmsSigRedTRCTag, cmsSigGreenTRCTag, cmsSigBlueTRCTag};
            for (int c = 0; c < 3; ++c) {
                const auto* curve = static_cast<const cmsToneCurve*>(cmsReadTag(cms.get(), tags[c]));
                if (!curve) { error = "missing HDR JPEG ICC transfer curve"; return false; }
                for (int i = 0; i < 256; ++i) raster.linear[c][i] = cmsEvalToneCurveFloat(curve, i / 255.0f);
            }
        }
    }

    tjscalingfactor scale = TJUNSCALED;
    if (edge > 0 && edge < std::max(w, h) && !tj3Get(handle, TJPARAM_LOSSLESS)) {
        int count = 0;
        const auto* factors = tj3GetScalingFactors(&count);
        for (int i = 0; i < count; ++i) {
            const auto f = factors[i];
            if (f.num * scale.denom < scale.num * f.denom && TJSCALED(std::max(w, h), f) >= edge) scale = f;
        }
    }
    if ((scale.num != scale.denom) && tj3SetScalingFactor(handle, scale) < 0) return failed();
    raster.w = TJSCALED(w, scale);
    raster.h = TJSCALED(h, scale);
    raster.channels = gain && cs == TJCS_GRAY ? 1 : 3;
    raster.bytes.resize(static_cast<size_t>(raster.w) * raster.h * raster.channels);
    return tj3Decompress8(handle, data, src->data_sz, raster.bytes.data(), 0,
                          raster.channels == 1 ? TJPF_GRAY : TJPF_RGB) == 0 || failed();
}

struct Sample {
    int a, b;
    float fraction;
};

std::vector<Sample> coordinates(int count, int source) {
    std::vector<Sample> result(count);
    for (int i = 0; i < count; ++i) {
        const double at = std::clamp((i + 0.5) * source / count - 0.5, 0.0, source - 1.0);
        const auto low = static_cast<int>(at);
        result[i] = {low, std::min(low + 1, source - 1), static_cast<float>(at - low)};
    }
    return result;
}

template<class ToFloat>
float interpolate(const Raster& im, const Sample& x, const Sample& y, int c, const ToFloat& to_float) {
    const auto* row_a = im.bytes.data() + static_cast<size_t>(y.a) * im.w * im.channels;
    const auto* row_b = im.bytes.data() + static_cast<size_t>(y.b) * im.w * im.channels;
    const int a = x.a * im.channels + c, b = x.b * im.channels + c;
    if (a == b && y.a == y.b) return to_float(row_a[a]);
    const float top = std::lerp(to_float(row_a[a]), to_float(row_a[b]), x.fraction);
    const float bottom = std::lerp(to_float(row_b[a]), to_float(row_b[b]), x.fraction);
    return std::lerp(top, bottom, y.fraction);
}

bool valid(const uhdr_gainmap_metadata_t& m) {
    if (!std::isfinite(m.hdr_capacity_min) || !std::isfinite(m.hdr_capacity_max) ||
        m.hdr_capacity_min <= 0 || m.hdr_capacity_max < m.hdr_capacity_min) return false;
    for (int c = 0; c < 3; ++c) {
        if (!std::isfinite(m.min_content_boost[c]) || !std::isfinite(m.max_content_boost[c]) ||
            !std::isfinite(m.offset_sdr[c]) || !std::isfinite(m.offset_hdr[c]) ||
            !std::isfinite(m.gamma[c]) || m.gamma[c] <= 0 || m.min_content_boost[c] <= 0 ||
            m.max_content_boost[c] < m.min_content_boost[c]) return false;
    }
    return true;
}
}  // namespace

bool hdr_jpeg_probe(const std::string& path, int& width, int& height, std::string& error) {
    Decoder decoder(uhdr_create_decoder(), uhdr_release_decoder);
    int orientation;
    if (!open_hdr(path, decoder, width, height, orientation, error)) return false;
    const auto* m = uhdr_dec_get_gainmap_metadata(decoder.get());
    if (!m || !valid(*m)) { error = "invalid HDR gain map metadata"; return false; }
    if (spk::raw::orientation_swaps_axes(orientation)) std::swap(width, height);
    return true;
}

bool hdr_jpeg_decode(const std::string& path, int max_edge, LinearImage& out, std::string& error) {
    Decoder decoder(uhdr_create_decoder(), uhdr_release_decoder);
    int w, h, orientation;
    if (!open_hdr(path, decoder, w, h, orientation, error)) return false;
    const auto* m = uhdr_dec_get_gainmap_metadata(decoder.get());
    if (!m || !valid(*m)) { error = "invalid HDR gain map metadata"; return false; }
    const auto metadata = *m;
    const int longest = std::max(w, h);
    const double scale = max_edge > 0 && max_edge < longest ? static_cast<double>(max_edge) / longest : 1.0;
    w = std::max(1, static_cast<int>(std::lround(w * scale)));
    h = std::max(1, static_cast<int>(std::lround(h * scale)));
    Raster base, map;
    if (!read_jpeg(uhdr_dec_get_base_image(decoder.get()), std::max(w, h), false, true, base, error) ||
        !read_jpeg(uhdr_dec_get_gainmap_image(decoder.get()), std::max(w, h), true, !metadata.use_base_cg, map, error)) return false;
    decoder.reset();  // The RGB and gain samples are all we need now.

    const auto base_gamut = base.gamut == UHDR_CG_UNSPECIFIED ? UHDR_CG_BT_709 : base.gamut;
    const auto gain_gamut = metadata.use_base_cg || map.gamut == UHDR_CG_UNSPECIFIED ? base_gamut : map.gamut;
    const auto to_gain_gamut = ultrahdr::getGamutConversionFn(gain_gamut, base_gamut);
    const auto to_linear_srgb = ultrahdr::getGamutConversionFn(UHDR_CG_BT_709, gain_gamut);
    if (!to_gain_gamut || !to_linear_srgb) { error = "unsupported HDR JPEG color space"; return false; }

    const auto base_x = coordinates(w, base.w), base_y = coordinates(h, base.h);
    const auto map_x = coordinates(w, map.w), map_y = coordinates(h, map.h);
    std::array<float, 3> lo{}, span{}, inv_gamma{};
    for (int c = 0; c < 3; ++c) {
        lo[c] = std::log2(metadata.min_content_boost[c]);
        span[c] = std::log2(metadata.max_content_boost[c]) - lo[c];
        inv_gamma[c] = 1.0f / metadata.gamma[c];
    }
    const bool swap = spk::raw::orientation_swaps_axes(orientation);
    LinearImage image;
    image.width = swap ? h : w;
    image.height = swap ? w : h;
    image.developer = "ultra-hdr-jpeg";
    image.rgb.resize(static_cast<size_t>(image.width) * image.height * 3);
    std::atomic<bool> finite{true};
    spk::ThreadPool::instance().run(image.height, [&](int first, int end) {
        bool row_ok = true;
        for (int y = first; y < end; ++y) for (int x = 0; x < image.width; ++x) {
            int sx, sy;
            spk::raw::oriented_source(x, y, orientation, w, h, sx, sy);
            std::array<float, 3> samples{};
            for (int c = 0; c < 3; ++c) {
                samples[c] = interpolate(base, base_x[sx], base_y[sy], c,
                                           [&](uint8_t code) { return base.linear[c][code]; });
            }
            auto rgb = to_gain_gamut(Color{{{samples[0], samples[1], samples[2]}}});
            samples = {rgb.r, rgb.g, rgb.b};
            const auto sample_gain = [&](int c) {
                return interpolate(map, map_x[sx], map_y[sy], c, [](uint8_t code) { return code / 255.0f; });
            };
            const float gray = map.channels == 1 ? sample_gain(0) : 0.0f;
            for (int c = 0; c < 3; ++c) {
                float g = map.channels == 1 ? gray : sample_gain(c);
                if (inv_gamma[c] != 1.0f) g = std::pow(g, inv_gamma[c]);
                // Weight = 1: reconstruct the file's HDR rendition, independent of display headroom.
                samples[c] = (samples[c] + metadata.offset_sdr[c]) * std::exp2(lo[c] + span[c] * g)
                    - metadata.offset_hdr[c];
            }
            rgb = to_linear_srgb(Color{{{samples[0], samples[1], samples[2]}}});
            samples = {rgb.r, rgb.g, rgb.b};
            float* dst = image.rgb.data() + (static_cast<size_t>(y) * image.width + x) * 3;
            for (int c = 0; c < 3; ++c) {
                dst[c] = samples[c];
                row_ok &= std::isfinite(dst[c]);
            }
        }
        if (!row_ok) finite.store(false, std::memory_order_relaxed);
    });
    if (!finite.load(std::memory_order_relaxed)) { error = "non-finite HDR JPEG samples"; return false; }
    out = std::move(image);
    return true;
}
}  // namespace spk::android_io
