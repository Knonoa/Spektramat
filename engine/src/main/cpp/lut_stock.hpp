// lut_stock.hpp -- looks that are colour tables rather than material.
//
// A LUT stock is a .cube file, the text format every grading tool reads and
// writes: TITLE, LUT_3D_SIZE, DOMAIN_MIN and DOMAIN_MAX, then size^3 lines of
// RGB with red slowest and blue fastest. It stands where a film and its paper
// stand: the corrected scene is encoded to sRGB, looked up in the cube,
// decoded again, and finished as any print is. There is no material behind
// it, so it has no grain, halation, paper, format or edge.
//
// The table is sampled tetrahedrally, each cell cut into six tetrahedra by
// the order of r, g and b, the way the usual GPU implementations do it, so a
// cube shows the same here as in a grading application. Values are clipped to
// the cube's domain: a look is display-referred, and a look's black and white
// are its own.
#pragma once

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "color_spaces.hpp"
#include "parallel.hpp"

namespace spk::lut {

// A stock of this form is a LUT; what follows the colon names the cube.
inline constexpr char kPrefix[] = "lut:";

inline bool is_lut_stock(const std::string& stock) { return stock.rfind(kPrefix, 0) == 0; }

inline constexpr int kMinSize = 2;
inline constexpr int kMaxSize = 256;

// The grain a LUT stock lays over its colour (its sidecar's "grain").
struct Grain {
    float amount = 0.0f;      // at the stock's own setting; 0: the look has no grain
    float size = 1.0f;        // a sigma of one pixel on a 3000-pixel 35 mm frame
    float agreement = 1.0f;   // how much two channels' grain move together: 1 one grain, as a monochrome film's; about .7 a colour negative's
};

struct Cube {
    int size = 0;                        // points on an edge
    std::vector<float> rgb;              // ((r * size + g) * size + b) * 3
    float domain_min[3] = {0, 0, 0};
    float domain_max[3] = {1, 1, 1};
    Grain grain;                         // from the .json beside the .cube
    bool monochrome = false;
};

// TITLE and LUT_3D_SIZE from the head of a file; the table itself is not read.
struct Header {
    std::string title;
    int size = 0;
};

inline void trim(const char* begin, const char* end, const char*& first, const char*& last) {
    while (begin < end && std::isspace((unsigned char)*begin)) ++begin;
    while (end > begin && std::isspace((unsigned char)end[-1])) --end;
    first = begin;
    last = end;
}

inline bool same_word(const char* begin, const char* end, const char* word) {
    const size_t length = (size_t)(end - begin);
    if (strlen(word) != length) return false;
    for (size_t i = 0; i < length; ++i)
        if (std::tolower((unsigned char)begin[i]) != std::tolower((unsigned char)word[i])) return false;
    return true;
}

// A file saved with a byte-order mark begins with one.
inline const char* after_bom(const std::string& text) {
    const char* p = text.c_str();
    if (text.size() >= 3 && (unsigned char)p[0] == 0xEF && (unsigned char)p[1] == 0xBB && (unsigned char)p[2] == 0xBF)
        return p + 3;
    return p;
}

inline bool read_header(const std::string& text, Header& header, std::string& error) {
    header = Header();
    const char* p = after_bom(text);
    const char* end = text.c_str() + text.size();
    for (int line = 0; p < end && line < 256; ++line) {
        const char* eol = (const char*)memchr(p, '\n', (size_t)(end - p));
        const char* stop = eol ? eol : end;
        const char *first, *last;
        trim(p, stop, first, last);
        p = eol ? eol + 1 : end;
        if (first == last || *first == '#') continue;
        const char* word_end = first;
        while (word_end < last && !std::isspace((unsigned char)*word_end)) ++word_end;
        if (same_word(first, word_end, "TITLE")) {
            const char *t, *u;
            trim(word_end, last, t, u);
            // the title may be quoted
            if (u - t >= 2 && *t == '"' && u[-1] == '"') { ++t; --u; }
            header.title.assign(t, (size_t)(u - t));
        } else if (same_word(first, word_end, "LUT_3D_SIZE")) {
            char* after = nullptr;
            const long size = strtol(word_end, &after, 10);
            if (after == word_end || size < kMinSize || size > kMaxSize) {
                error = "LUT_3D_SIZE must be " + std::to_string(kMinSize) + ".." + std::to_string(kMaxSize);
                return false;
            }
            header.size = (int)size;
            return true;
        } else if (std::isdigit((unsigned char)*first) || *first == '-' || *first == '+' || *first == '.') {
            break;   // the table has begun
        }
    }
    error = header.size ? "" : "no LUT_3D_SIZE: a look must be a 3D LUT";
    return header.size > 0;
}

// The whole file. False and `error` for anything that is not one 3D table.
inline bool parse_cube(const std::string& text, Cube& cube, std::string& error) {
    cube = Cube();
    Header header;
    std::vector<float> values;
    bool has_min = false, has_max = false, has_1d = false;
    const char* p = after_bom(text);
    const char* end = text.c_str() + text.size();
    int number = 0;
    while (p < end) {
        ++number;
        const char* eol = (const char*)memchr(p, '\n', (size_t)(end - p));
        const char* stop = eol ? eol : end;
        const char *first, *last;
        trim(p, stop, first, last);
        p = eol ? eol + 1 : end;
        if (first == last || *first == '#') continue;
        const char* word_end = first;
        while (word_end < last && !std::isspace((unsigned char)*word_end)) ++word_end;
        if (std::isalpha((unsigned char)*first)) {
            if (same_word(first, word_end, "TITLE")) {
                const char *t, *u;
                trim(word_end, last, t, u);
                if (u - t >= 2 && *t == '"' && u[-1] == '"') { ++t; --u; }
                // kept in the header: the catalog reads names from there
                header.title.assign(t, (size_t)(u - t));
            } else if (same_word(first, word_end, "LUT_3D_SIZE")) {
                char* after = nullptr;
                const long size = strtol(word_end, &after, 10);
                if (after == word_end || size < kMinSize || size > kMaxSize) {
                    error = "LUT_3D_SIZE must be " + std::to_string(kMinSize) + ".." + std::to_string(kMaxSize);
                    return false;
                }
                cube.size = (int)size;
                values.reserve((size_t)cube.size * cube.size * cube.size * 3);
            } else if (same_word(first, word_end, "LUT_1D_SIZE")) {
                has_1d = true;
            } else if (same_word(first, word_end, "DOMAIN_MIN") || same_word(first, word_end, "DOMAIN_MAX")) {
                const bool is_min = same_word(first, word_end, "DOMAIN_MIN");
                float* into = is_min ? cube.domain_min : cube.domain_max;
                const char* at = word_end;
                for (int c = 0; c < 3; ++c) {
                    char* after = nullptr;
                    const float v = strtof(at, &after);
                    if (after == at || !std::isfinite(v)) {
                        error = std::string(first, (size_t)(word_end - first)) + " takes three finite numbers";
                        return false;
                    }
                    into[c] = v;
                    at = after;
                }
                (is_min ? has_min : has_max) = true;
            }
            // LUT_1D_INPUT_RANGE and the other keywords of the format describe
            // a 1D table, which a look does not have.
            continue;
        }
        float line[3];
        const char* at = first;
        for (int c = 0; c < 3; ++c) {
            char* after = nullptr;
            line[c] = strtof(at, &after);
            if (after == at || !std::isfinite(line[c])) {
                error = "line " + std::to_string(number) + " is not three finite numbers";
                return false;
            }
            at = after;
        }
        if (!cube.size) { error = "LUT_3D_SIZE must come before the table"; return false; }
        if (values.size() >= (size_t)cube.size * cube.size * cube.size * 3) {
            error = "the table has more lines than LUT_3D_SIZE^3";
            return false;
        }
        values.push_back(line[0]);
        values.push_back(line[1]);
        values.push_back(line[2]);
    }
    if (has_1d) { error = "the file carries a 1D LUT; a look must be one 3D LUT"; return false; }
    if (!cube.size) { error = "no LUT_3D_SIZE: a look must be a 3D LUT"; return false; }
    if (values.size() != (size_t)cube.size * cube.size * cube.size * 3) {
        error = "the table has " + std::to_string(values.size() / 3) + " of " +
                std::to_string((size_t)cube.size * cube.size * cube.size) + " lines";
        return false;
    }
    for (int c = 0; c < 3; ++c) {
        if (!has_min) cube.domain_min[c] = 0;
        if (!has_max) cube.domain_max[c] = 1;
        if (!(cube.domain_max[c] > cube.domain_min[c])) { error = "DOMAIN_MAX must be above DOMAIN_MIN"; return false; }
    }
    cube.rgb = std::move(values);
    return true;
}

// One encoded sRGB pixel through the cube. `in` and `out` may be the same.
inline void sample(const Cube& cube, const float in[3], float out[3]) {
    const int n = cube.size;
    const float m = (float)(n - 1);
    float x[3];
    int base[3];
    for (int c = 0; c < 3; ++c) {
        const float t = std::clamp((in[c] - cube.domain_min[c]) / (cube.domain_max[c] - cube.domain_min[c]), 0.0f, 1.0f);
        x[c] = t * m;
        base[c] = std::min((int)x[c], n - 2);
        x[c] -= (float)base[c];
    }
    const float r = x[0], g = x[1], b = x[2];
    const auto at = [&](int dr, int dg, int db) -> const float* {
        return &cube.rgb[3 * (((size_t)(base[0] + dr) * n + (size_t)(base[1] + dg)) * n + (size_t)(base[2] + db))];
    };
    const float *c000 = at(0, 0, 0), *c111 = at(1, 1, 1), *first, *second, *third;
    float fr, fs, ft;
    if (r >= g && g >= b)       { first = at(1,0,0); second = at(1,1,0); third = c111; fr = r; fs = g; ft = b; }
    else if (r >= b && b >= g)  { first = at(1,0,0); second = at(1,0,1); third = c111; fr = r; fs = b; ft = g; }
    else if (b >= r && r >= g)  { first = at(0,0,1); second = at(1,0,1); third = c111; fr = b; fs = r; ft = g; }
    else if (g >= r && r >= b)  { first = at(0,1,0); second = at(1,1,0); third = c111; fr = g; fs = r; ft = b; }
    else if (g >= b && b >= r)  { first = at(0,1,0); second = at(0,1,1); third = c111; fr = g; fs = b; ft = r; }
    else                        { first = at(0,0,1); second = at(0,1,1); third = c111; fr = b; fs = g; ft = r; }
    for (int c = 0; c < 3; ++c)
        out[c] = c000[c] + (first[c] - c000[c]) * fr + (second[c] - first[c]) * fs + (third[c] - second[c]) * ft;
}

// sRGB's curve over [0, 1] as a line the curve passes within half a
// millionth: two pow() per channel were most of a LUT render's time.
class SrgbCurve {
public:
    enum { kSamples = 4097 };
    SrgbCurve() {
        for (int i = 0; i < kSamples; ++i) {
            const float v = (float)i / (kSamples - 1);
            encode_[i] = output_encode(v, "sRGB");
            decode_[i] = output_decode(v, "sRGB");
        }
    }
    float encode(float v) const { return lookup(encode_, std::clamp(v, 0.0f, 1.0f)); }
    float decode(float v) const { return lookup(decode_, std::clamp(v, 0.0f, 1.0f)); }
private:
    static float lookup(const float* table, float v) {
        const float x = v * (kSamples - 1);
        const int i = std::min((int)x, kSamples - 2);
        const float f = x - (float)i;
        return table[i] + (table[i + 1] - table[i]) * f;
    }
    float encode_[kSamples], decode_[kSamples];
};

inline const SrgbCurve& srgb_curve() {
    static const SrgbCurve curve;
    return curve;
}

// Row-major linear sRGB -> linear `space`, for a space output_color_space() knows.
inline void to_output_matrix(const std::string& space, float m[9]) {
    for (int i = 0; i < 9; ++i) m[i] = i % 4 == 0 ? 1.0f : 0.0f;
    if (space == "sRGB") return;
    const Mat3& to_xyz = output_color_space("sRGB").to_xyz;
    const Mat3& from_xyz = output_color_space(space).from_xyz;
    for (int r = 0; r < 3; ++r) for (int c = 0; c < 3; ++c)
        m[3 * r + c] = (float)(from_xyz.m[3 * r] * to_xyz.m[c] + from_xyz.m[3 * r + 1] * to_xyz.m[3 + c] +
                               from_xyz.m[3 * r + 2] * to_xyz.m[6 + c]);
}

// One corrected scene pixel, scene-linear sRGB, through the cube and set
// down in linear RGB of the output space. What lies outside the cube's SDR
// range is clipped, as it is on the picture with no film at all. `intensity`
// is how much of the look is taken: 0 the bare scene, 1 the whole look, up
// to 2 beyond it. Every path that wears a LUT stock goes through here: a
// finished print, and the three cubes the viewfinder, the recording and the
// photo preview are shown through.
inline void stock_point(const Cube& cube, const float scene[3], const float to_output[9], float intensity, float out[3]) {
    const SrgbCurve& curve = srgb_curve();
    float encoded[3], looked[3], linear[3];
    for (int c = 0; c < 3; ++c) encoded[c] = curve.encode(scene[c]);
    sample(cube, encoded, looked);
    for (int c = 0; c < 3; ++c) {
        // the bare scene is the clipped input decoded again: the same pixel with no look on it
        const float bare = curve.decode(encoded[c]);
        linear[c] = std::clamp(bare + (curve.decode(looked[c]) - bare) * intensity, 0.0f, 1.0f);
    }
    for (int r = 0; r < 3; ++r)
        out[r] = to_output[3 * r] * linear[0] + to_output[3 * r + 1] * linear[1] + to_output[3 * r + 2] * linear[2];
}

// ---- what the .json beside a .cube says

// The text of the value `key` names between `from` and `to`: a string's
// contents, a number, true or false, or an object with its braces. Only the
// sidecars this project writes are read this way, small and flat as they are.
namespace detail {
inline bool json_value(const std::string& text, const std::string& key, size_t from, size_t to, size_t& begin, size_t& end) {
    size_t at = from;
    while ((at = text.find('"', at)) != std::string::npos && at < to) {
        const size_t close = text.find('"', at + 1);
        if (close == std::string::npos || close >= to) return false;
        if (text.compare(at + 1, close - at - 1, key) == 0) {
            size_t v = close + 1;
            while (v < to && (std::isspace((unsigned char)text[v]) || text[v] == ':')) ++v;
            if (v >= to) return false;
            if (text[v] == '"') {
                const size_t stop = text.find('"', v + 1);
                if (stop == std::string::npos) return false;
                begin = v + 1; end = stop;
                return true;
            }
            if (text[v] == '{') {
                int depth = 0;
                for (size_t i = v; i < to; ++i) {
                    if (text[i] == '{') ++depth;
                    else if (text[i] == '}' && --depth == 0) { begin = v; end = i + 1; return true; }
                }
                return false;
            }
            begin = v;
            end = v;
            while (end < to && text[end] != ',' && text[end] != '}' && text[end] != ']') ++end;
            while (end > begin && std::isspace((unsigned char)text[end - 1])) --end;
            return end > begin;
        }
        at = close + 1;
    }
    return false;
}
}  // namespace detail

// A cube's sidecar: {"grain": {"amount": 0.8, "size": 1.1, "colour": 0.7}, "monochrome": true}.
// `colour` is how much the three channels' grain agree: 1 one grain, as a
// monochrome film's is; about .7 a colour negative's. An empty sidecar is a
// look with no grain. False and `error` for a value out of range.
inline bool read_sidecar(const std::string& json, Cube& cube, std::string& error) {
    cube.grain = Grain();
    cube.monochrome = false;
    size_t begin = 0, end = 0;
    if (detail::json_value(json, "monochrome", 0, json.size(), begin, end) && json.substr(begin, end - begin) == "true")
        cube.monochrome = true;
    // no "grain" object: a look with no grain
    if (!detail::json_value(json, "grain", 0, json.size(), begin, end)) return true;
    const std::string grain = json.substr(begin, end - begin);
    const auto number = [&](const char* key, const char* other, float lo, float hi, float& into) {
        size_t b, e;
        if (!(detail::json_value(grain, key, 0, grain.size(), b, e) ||
              (other && detail::json_value(grain, other, 0, grain.size(), b, e)))) return true;
        const std::string token = grain.substr(b, e - b);
        char* after = nullptr;
        const float v = strtof(token.c_str(), &after);
        if (after != token.c_str() && *after == 0 && std::isfinite(v) && v >= lo && v <= hi) {
            into = v;
            return true;
        }
        error = std::string("grain.") + key + " must be a number from " + std::to_string(lo) + " to " + std::to_string(hi);
        return false;
    };
    if (!number("amount", nullptr, 0.0f, 2.0f, cube.grain.amount) ||
        !number("size", nullptr, 0.3f, 3.0f, cube.grain.size) ||
        !number("colour", "color", 0.0f, 1.0f, cube.grain.agreement)) return false;
    return true;
}

// ---- the grain

inline uint64_t mix64(uint64_t x) {
    x += 0x9e3779b97f4a7c15ULL;
    x = (x ^ (x >> 30)) * 0xbf58476d1ce4e5b9ULL;
    x = (x ^ (x >> 27)) * 0x94d049bb133111ebULL;
    return x ^ (x >> 31);
}

inline float grain_uniform(uint64_t v) { return (float)(v >> 11) * (1.0f / 9007199254740992.0f); }

// Three hashed uniforms less their mean, scaled to unit variance: a bell two
// units either side of it, cheap enough for every pixel of a photograph. All
// three follow the pixel and the seed, so no picture's grain leans one way.
inline float grain_bell(uint64_t pixel, uint64_t seed, uint64_t salt) {
    const uint64_t base = mix64(seed + salt * 0x9e3779b97f4a7c15ULL);
    return 2.0f * (grain_uniform(mix64(pixel ^ base)) + grain_uniform(mix64(pixel * 0xd6e8feb86659fd93ULL ^ base)) +
                   grain_uniform(mix64(pixel * 0xa5a3564e27f886b1ULL + base)) - 1.5f);
}

// Blurs `plane` (w x h) with a Gaussian of `sigma` and keeps its variance.
inline void grain_blur(std::vector<float>& plane, int w, int h, float sigma) {
    const int radius = (int)std::ceil(2.5f * sigma);
    std::vector<float> kernel(2 * radius + 1);
    float squares = 0.0f;
    for (int k = -radius; k <= radius; ++k) {
        const float g = std::exp(-(float)k * k / (2.0f * sigma * sigma));
        kernel[k + radius] = g;
        squares += g * g;
    }
    // white noise of unit variance through a kernel comes out with the sum of its squares
    const float normalise = 1.0f / std::sqrt(squares);
    for (float& k : kernel) k *= normalise;
    std::vector<float> rows((size_t)w * h);
    spk::parallel_for(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* src = &plane[(size_t)y * w];
            float* dst = &rows[(size_t)y * w];
            for (int x = 0; x < w; ++x) {
                float v = 0.0f;
                for (int k = -radius; k <= radius; ++k) v += kernel[k + radius] * src[std::clamp(x + k, 0, w - 1)];
                dst[x] = v;
            }
        }
    });
    spk::parallel_for(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* dst = &plane[(size_t)y * w];
            for (int x = 0; x < w; ++x) {
                float v = 0.0f;
                for (int k = -radius; k <= radius; ++k) v += kernel[k + radius] * rows[(size_t)std::clamp(y + k, 0, h - 1) * w + x];
                dst[x] = v;
            }
        }
    });
}

// The grain a LUT stock lays over its colour, in linear light. It is white
// noise blurred to the stock's grain size: one noise for every channel of a
// monochrome look, a part shared and a part each channel's own for a colour
// one. It is strongest in the mid-tones and multiplies the light, so black
// stays clean and white stays white. A stock's grain has one size on the
// film: `size` 1 is a sigma of one pixel on a 3000-pixel 35 mm frame, and
// from there the grain follows `long_edge`, the picture's long edge in
// pixels, and `film_mm`, the frame's on the film, so that it reads the same
// on a thumbnail and on a print. `amount` is the darkroom's control, 1 at the
// stock's own. The same `seed` gives the same grain. False when cancelled.
inline bool apply_grain(const Grain& grain, float amount, float film_mm, int long_edge, uint64_t seed,
                        float* const planes[3], int w, int h, const std::function<bool()>& cancel) {
    if (!(grain.amount > 0.0f) || !(amount > 0.0f) || w <= 0 || h <= 0) return true;
    const float strength = 0.16f * grain.amount * amount;   // the grain's reach at mid-grey, as a share of the light
    const float per_mm = (float)(long_edge > 0 ? long_edge : 3000) / (film_mm > 0.0f ? film_mm : 35.0f);
    const float sigma = std::clamp(grain.size * per_mm / (3000.0f / 35.0f), 0.0f, 6.0f);
    const bool separate = grain.agreement < 0.999f;
    const size_t count = (size_t)w * h;
    std::vector<float> shared(count), own[3];
    if (separate) for (auto& p : own) p.resize(count);
    std::atomic<bool> stopped{false};
    spk::parallel_for(h, [&](int y0, int y1) {
        if (cancel()) { stopped.store(true); return; }
        for (int y = y0; y < y1; ++y) for (int x = 0; x < w; ++x) {
            const size_t i = (size_t)y * w + x;
            const uint64_t key = seed * 0x9e3779b97f4a7c15ULL + i;
            shared[i] = grain_bell(key, seed, 0x51ed270b2f3c8e7bULL);
            if (separate) for (int c = 0; c < 3; ++c) own[c][i] = grain_bell(key, seed, 0x51ed270b2f3c8e7bULL + 1 + c);
        }
    });
    if (stopped.load()) return false;
    if (sigma >= 0.35f) {
        grain_blur(shared, w, h, sigma);
        if (separate) for (auto& p : own) grain_blur(p, w, h, sigma);
    }
    const float common = std::sqrt(grain.agreement), own_part = std::sqrt(std::max(0.0f, 1.0f - grain.agreement));
    spk::parallel_for(h, [&](int y0, int y1) {
        for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; ++i) {
            const float light = 0.2126f * planes[0][i] + 0.7152f * planes[1][i] + 0.0722f * planes[2][i];
            // film shows its grain neither in the dense blacks nor in the clear whites
            const float reach = light > 0.0f && light < 1.0f ? 4.0f * light * (1.0f - light) : 0.0f;
            for (int c = 0; c < 3; ++c) {
                const float noise = common * shared[i] + (separate ? own_part * own[c][i] : 0.0f);
                planes[c][i] *= 1.0f + strength * reach * noise;
            }
        }
    });
    return true;
}

// The cubes the engine may be asked for, by stock id. A cube is parsed once;
// a render keeps the one it started with even if the same name is replaced.
class Library {
public:
    // `sidecar` is the .json beside the cube, empty when there is none.
    bool add(const std::string& id, const std::string& text, const std::string& sidecar, std::string& error) {
        auto cube = std::make_shared<Cube>();
        if (!parse_cube(text, *cube, error) || !read_sidecar(sidecar, *cube, error)) return false;
        std::lock_guard<std::mutex> lock(mutex_);
        cubes_[id] = std::move(cube);
        return true;
    }
    void remove(const std::string& id) {
        std::lock_guard<std::mutex> lock(mutex_);
        cubes_.erase(id);
    }
    void clear() {
        std::lock_guard<std::mutex> lock(mutex_);
        cubes_.clear();
    }
    std::shared_ptr<const Cube> get(const std::string& id) const {
        std::lock_guard<std::mutex> lock(mutex_);
        const auto it = cubes_.find(id);
        return it == cubes_.end() ? nullptr : it->second;
    }
    std::vector<std::string> ids() const {
        std::lock_guard<std::mutex> lock(mutex_);
        std::vector<std::string> names;
        for (const auto& entry : cubes_) names.push_back(entry.first);
        return names;
    }
private:
    mutable std::mutex mutex_;
    std::map<std::string, std::shared_ptr<const Cube>> cubes_;
};

// "faded_film" -> "Faded Film": what a cube without a TITLE is called.
inline std::string name_from_stem(const std::string& stem) {
    std::string name;
    bool start = true;
    for (char c : stem) {
        if (c == '_' || c == '-') {
            if (!name.empty() && name.back() != ' ') name += ' ';
            start = true;
            continue;
        }
        if (start) { name += (char)std::toupper((unsigned char)c); start = false; }
        else name += c;
    }
    while (!name.empty() && name.back() == ' ') name.pop_back();
    return name;
}

// A file name names a cube: lower-case letters, digits, "-" and "_".
inline bool valid_stem(const std::string& stem) {
    if (stem.empty() || stem.size() > 64) return false;
    for (char c : stem)
        if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_')) return false;
    return true;
}

}  // namespace spk::lut
