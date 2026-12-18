// lut_stock.hpp -- looks that are colour tables rather than material.
//
// A bundled LUT stock is a .cube file, the text format every grading tool reads and
// writes: TITLE, LUT_3D_SIZE, DOMAIN_MIN and DOMAIN_MAX, then size^3 lines of
// RGB. Shipped assets are blue-fastest; external .cube files are red-fastest.
// A LUT replaces both film and paper: the corrected scene is encoded to
// the selected input space, looked up, decoded and finished as any print is.
// There is no material behind it, so it has no material halation or paper.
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
    // Optional input curves (Resolve .cube). A pure 1D table has size == 0.
    std::vector<float> curves;
    float curve_min[3] = {0, 0, 0}, curve_max[3] = {1, 1, 1};
    int three_dl_bits = 0, hald_level = 0;
    // Wire codes in LutProfile.kt. Never inferred from filenames or comments.
    int input = 0, output = 0;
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

// Keep the original asset layout without imposing it on external grading tools.
enum class CubeOrder { BundledBlueFastest, StandardRedFastest };
inline bool parse_cube(const std::string& text, Cube& cube, std::string& error,
                       CubeOrder order = CubeOrder::BundledBlueFastest) {
    cube = Cube();
    error.clear();
    const bool external = order == CubeOrder::StandardRedFastest;
    const int limit = external ? 65 : kMaxSize;
    bool has_min = false, has_max = false, curve_range = false, grid_range = false;
    size_t curves = 0;
    int max_code = 0;
    size_t rows = 0, count = 0;
    const char* p = after_bom(text);
    const char* end = text.c_str() + text.size();
    int number = 0;
    auto fail = [&](const char* message) {
        error = "line " + std::to_string(number) + ": " + message;
        return false;
    };
    while (p < end) {
        ++number;
        const char* eol = (const char*)memchr(p, '\n', (size_t)(end - p));
        const char* stop = eol ? eol : end;
        const char *first, *last;
        const auto comment = (const char*)memchr(p, '#', (size_t)(stop - p));
        trim(p, comment ? comment : stop, first, last);
        p = eol ? eol + 1 : end;
        if (first == last) continue;
        const char* word_end = first;
        while (word_end < last && !std::isspace((unsigned char)*word_end)) ++word_end;
        auto keyword = [&](const char* word) { return same_word(first, word_end, word); };
        const char* at = first;
        // strtof skips newlines. Check every token boundary, including missing
        // components and trailing junk, before accepting an untrusted row.
        auto spaces = [&] { while (at < last && std::isspace((unsigned char)*at)) ++at; };
        auto numbers = [&](float* values, int n) {
            for (int i = 0; i < n; ++i) {
                spaces();
                if (at == last) return false;
                char* after = nullptr;
                const float v = strtof(at, &after);
                if (after == at || after > last || (after < last && !std::isspace((unsigned char)*after)) ||
                    !std::isfinite(v) || std::fabs(v) > 1e10f) return false;
                values[i] = v;
                at = after;
            }
            spaces();
            return at == last;
        };
        auto integer_code = [&](int& value) {
            if (at == last || !std::isdigit((unsigned char)*at)) return false;
            char* after = nullptr;
            const long v = strtol(at, &after, 10);
            if (after > last || v < 0 || v > 65535 || (after < last && !std::isspace((unsigned char)*after))) return false;
            value = (int)v;
            at = after;
            spaces();
            return true;
        };
        if (std::isalpha((unsigned char)*first)) {
            if (rows || cube.three_dl_bits) return fail("unexpected keyword in table");
            at = word_end;
            if (keyword("TITLE")) continue;
            if (external && keyword("LUT_1D_SIZE")) {
                spaces();
                char* after = nullptr;
                const long n = strtol(at, &after, 10);
                if (curves || after == at || after > last || n < 2 || n > 65536) return fail("invalid LUT_1D_SIZE");
                at = after;
                spaces();
                if (at != last) return fail("invalid LUT_1D_SIZE");
                curves = (size_t)n;
                cube.curves.resize(3 * curves);
            } else if (external && keyword("LUT_1D_INPUT_RANGE")) {
                float range[2];
                if (curve_range || !numbers(range, 2) || range[0] >= range[1]) return fail("invalid 1D range");
                std::fill_n(cube.curve_min, 3, range[0]);
                std::fill_n(cube.curve_max, 3, range[1]);
                curve_range = true;
            } else if (keyword("LUT_3D_SIZE")) {
                spaces();
                if (cube.size || at == last) return fail("missing or repeated LUT_3D_SIZE");
                char* after = nullptr;
                const long n = strtol(at, &after, 10);
                if (after == at || after > last || n < kMinSize || n > limit)
                    return fail(external ? "LUT_3D_SIZE must be 2..65" : "invalid LUT_3D_SIZE");
                at = after;
                spaces();
                if (at != last) return fail("invalid LUT_3D_SIZE");
                cube.size = (int)n;
                count = (size_t)n * n * n;
                cube.rgb.resize(3 * count);
            } else if (keyword("DOMAIN_MIN") || keyword("DOMAIN_MAX")) {
                const bool low = keyword("DOMAIN_MIN");
                bool& seen = low ? has_min : has_max;
                if (seen || !numbers(low ? cube.domain_min : cube.domain_max, 3)) return fail("invalid or repeated domain");
                seen = true;
            } else if (keyword("LUT_3D_INPUT_RANGE")) {
                float range[2];
                if (has_min || has_max || !numbers(range, 2)) return fail("invalid or conflicting input range");
                std::fill_n(cube.domain_min, 3, range[0]);
                std::fill_n(cube.domain_max, 3, range[1]);
                grid_range = has_min = has_max = true;
            } else return fail("unsupported LUT header");
            continue;
        }
        // Headerless Photoshop/Flame .3dl: only accept full-range uniform integer
        // knots and an unambiguous full-scale output. Its blue axis advances first.
        if (external && !count && !curves && !has_min && !has_max && !curve_range) {
            int knots[65], n = 0;
            while (at != last) {
                if (n == 65 || !integer_code(knots[n])) return fail("invalid 3dl knots");
                ++n;
            }
            if (n < 4 || (knots[n-1] != 255 && knots[n-1] != 1023 && knots[n-1] != 4095 && knots[n-1] != 65535))
                return fail("missing 3dl input grid");
            for (int i = 0; i < n; ++i)
                if (std::abs(knots[i]*(n-1) - knots[n-1]*i)*2 > n-1) return fail("nonuniform 3dl grid");
            cube.size = n;
            count = (size_t)n * n * n;
            cube.rgb.resize(3 * count);
            cube.three_dl_bits = -1;
            continue;
        }
        if (rows >= curves + count) return fail("missing size or excess rows");
        if (rows < curves) {
            if (!numbers(cube.curves.data() + rows*3, 3)) return fail("invalid curve row");
        } else {
            const size_t n = cube.size, i = rows - curves;
            const size_t index = external && !cube.three_dl_bits ? (i % n * n + i / n % n) * n + i / (n * n) : i;
            auto dst = cube.rgb.data() + index * 3;
            if (cube.three_dl_bits) {
                for (int c = 0; c < 3; ++c) {
                    int v;
                    if (!integer_code(v)) return fail("invalid 3dl code");
                    dst[c] = (float)v;
                    max_code = std::max(max_code, v);
                }
                if (at != last) return fail("invalid 3dl row");
            } else if (!numbers(dst, 3)) return fail("expected three finite numbers");
        }
        ++rows;
    }
    if (!rows || rows != count + curves) return fail("missing or incomplete table");
    if (curve_range && !curves) return fail("orphan 1D range");
    if (grid_range && !count) return fail("orphan 3D range");
    for (int c = 0; c < 3; ++c)
        if (!(cube.domain_max[c] > cube.domain_min[c])) return fail("invalid domain");
    if (curves && !grid_range && (has_min || has_max)) {
        if (count || curve_range) return fail("ambiguous curve domain");
        std::copy_n(cube.domain_min, 3, cube.curve_min);
        std::copy_n(cube.domain_max, 3, cube.curve_max);
    }
    if (cube.three_dl_bits) {
        for (int bits : {8, 10, 12, 16}) if (max_code == (1 << bits)-1) cube.three_dl_bits = bits;
        if (cube.three_dl_bits < 0) return fail("ambiguous 3dl output depth");
        for (float& v : cube.rgb) v /= (float)max_code;
    }
    return true;
}

// A shaper is applied before the 3D domain, never clipped to the display in between.
inline void lookup_table(const Cube& cube, const float in[3], float out[3]) {
    float shaped[3];
    if (!cube.curves.empty()) {
        const int last = (int)(cube.curves.size()/3) - 1;
        for (int c = 0; c < 3; ++c) {
            const float t = std::clamp((in[c]-cube.curve_min[c])/(cube.curve_max[c]-cube.curve_min[c]), 0.f, 1.f) * last;
            const int i = std::min((int)t, last-1);
            const float a = cube.curves[3*i+c];
            shaped[c] = a + (t-i) * (cube.curves[3*i+3+c]-a);
        }
        if (!cube.size) { std::copy_n(shaped, 3, out); return; }
        in = shaped;
    }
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

// D65 linear BT.709/sRGB to camera primaries. Matrices composed from IEC/BT.709
// and the V-Gamut, S-Gamut3.Cine, S-Gamut3, DJI D-Gamut XYZ matrices (Colour 0.4.7).
// Normalised code values, not legal-range video. No guess about the originating camera.
inline void encode_input(int profile, const float linear[3], float coded[3]) {
    static constexpr float camera[][9] = {
        {.58519634f,.32264203f,.09216217f, .07858844f,.81962681f,.10178458f, .02279402f,.11421673f,.86298831f},
        {.64567948f,.25911455f,.09520598f, .08752999f,.75969956f,.15277045f, .03695742f,.12928090f,.83376168f},
        {.56604908f,.34276309f,.09118783f, .07696138f,.79905450f,.12398412f, .02235091f,.10861205f,.86903704f},
        {.61622462f,.28570989f,.09809492f, .05046052f,.79898645f,.15048488f, .02922047f,.16032890f,.81062465f},
    };
    for (int c = 0; c < 3; ++c) {
        float x = linear[c];
        if (profile >= 4 && profile <= 7) {
            const auto* row = camera[profile-4] + 3*c;
            x = row[0]*linear[0] + row[1]*linear[1] + row[2]*linear[2];
        }
        switch (profile) {
            case 1: coded[c] = x < .018f ? 4.5f*x : 1.099f*std::pow(x, .45f)-.099f; break;
            case 2: coded[c] = std::pow(x, 1.f/2.4f); break;
            case 3: coded[c] = x; break;
            case 4: coded[c] = x < .01f ? 5.6f*x+.125f : .241514f*std::log10(x+.00873f)+.598206f; break;
            case 5: case 6:
                coded[c] = (x < .01125f ? x*(171.2102946929f-95.f)/.01125f+95.f :
                    420.f+261.5f*std::log10((x+.01f)/.19f))/1023.f; break;
            case 7: coded[c] = x <= .0078f ? 6.025f*x+.0929f : .256663f*std::log10(.9892f*x+.0108f)+.584555f; break;
            default: coded[c] = srgb_curve().encode(x);
        }
    }
}

// Common encoded sRGB boundary for previews, prints and lab re-export. The default
// path is unchanged. `in` and `out` may alias (the lab samples in place).
inline void sample(const Cube& cube, const float in[3], float out[3]) {
    float converted[3];
    if (cube.input) {
        float linear[3];
        for (int c=0; c<3; ++c) linear[c] = srgb_curve().decode(in[c]);
        encode_input(cube.input, linear, converted);
        in = converted;
    }
    lookup_table(cube, in, out);
    if (cube.output) for (int c=0; c<3; ++c) {
        const float y = std::clamp(out[c], 0.f, 1.f);
        const float x = cube.output == 1 ? (y < .081f ? y/4.5f : std::pow((y+.099f)/1.099f, 1.f/.45f)) :
                        cube.output == 2 ? std::pow(y, 2.4f) : y;
        out[c] = srgb_curve().encode(x);
    }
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
