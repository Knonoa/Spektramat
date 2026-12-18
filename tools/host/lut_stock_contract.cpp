// lut_stock.hpp: the .cube reader and its sidecar, the tetrahedral sampler,
// a pixel's way through a cube at an intensity, the grain a stock lays over
// its colour, and the cubes the three preview paths bake.
#include "lt_fast.hpp"
#include "lt_photo_preview.hpp"
#include "lt_preview.hpp"
#include "lt_video.hpp"
#include "lut_stock.hpp"
#include "lut_texture_finish.hpp"
#include <array>
#include <limits>
#include <cmath>
#include <cstdio>
#include <random>
#include <string>
#include <vector>

using spk::lut::Cube;

namespace {

Cube parsed(const std::string& text, const std::string& sidecar = "") {
    Cube cube;
    std::string error;
    if (!spk::lut::parse_cube(text, cube, error) || !spk::lut::read_sidecar(sidecar, cube, error)) {
        std::printf("  parse failed: %s (near: %.40s)\n", error.c_str(), text.c_str());
    }
    return cube;
}

// A cube of `size` whose every point is what `value` makes of its place in the cube.
template <typename Fn>
std::string cube_text(int size, Fn value) {
    char line[160];
    std::string text = "LUT_3D_SIZE " + std::to_string(size) + "\n";
    for (int r = 0; r < size; ++r) for (int g = 0; g < size; ++g) for (int b = 0; b < size; ++b) {
        const float v[3] = {float(r) / (size - 1), float(g) / (size - 1), float(b) / (size - 1)};
        const float out[3] = {value(v[0], v[1], v[2], 0), value(v[0], v[1], v[2], 1), value(v[0], v[1], v[2], 2)};
        std::snprintf(line, sizeof line, "%.6f %.6f %.6f\n", out[0], out[1], out[2]);
        text += line;
    }
    return text;
}

const float kIdentity[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
const auto kNever = std::function<bool()>{[]{ return false; }};

// Mean and standard deviation of a plane.
std::pair<double, double> moments(const std::vector<float>& plane) {
    double sum = 0, squares = 0;
    for (float v : plane) { sum += v; squares += (double)v * v; }
    const double mean = sum / plane.size();
    return {mean, std::sqrt(std::max(0.0, squares / plane.size() - mean * mean))};
}

// A flat grey picture through a stock's grain: the red plane after it. `edge` is
// the picture's long edge as the engine would name it; the picture itself is
// kept small.
std::vector<float> grained(float grey, const spk::lut::Grain& grain, float amount, float film_mm, uint64_t seed, int edge) {
    std::vector<float> planes[3];
    for (auto& plane : planes) plane.assign(256 * 256, grey);
    float* colour[3] = {planes[0].data(), planes[1].data(), planes[2].data()};
    spk::lut::apply_grain(grain, amount, film_mm, edge, seed, colour, 256, 256, kNever);
    return planes[0];
}

}  // namespace

int main() {
    std::setvbuf(stdout, nullptr, _IONBF, 0);
    int failures = 0, before = 0;
    std::string error;
    const auto section = [&](const char* name) {
        std::printf("%-36s %d\n", name, failures - before);
        before = failures;
    };

    // ---- the reader
    {
        const std::string text = "\xEF\xBB\xBF# a comment\r\nTITLE \"Test Look\"\r\nDOMAIN_MIN 0 0 0\r\nDOMAIN_MAX 1 1 1\r\n"
                                 "LUT_3D_SIZE 2\r\n0 0 0\r\n0 0 1\r\n0 1 0\r\n0 1 1\r\n1 0 0\r\n1 0 1\r\n1 1 0\r\n1 1 1\r\n";
        const Cube cube = parsed(text);
        failures += cube.size != 2 || cube.rgb.size() != 8 * 3;
        if (cube.rgb.size() == 8 * 3)
            failures += cube.rgb[3 * 3 + 1] != 1.f || cube.rgb[3 * 7 + 2] != 1.f;   // (r, g, b) = (0, 1, 1) -> (0, 1, 1)
        spk::lut::Header header;
        failures += !spk::lut::read_header(text.substr(0, 200), header, error) || header.size != 2 || header.title != "Test Look";
    }
    {
        Cube cube;
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n", cube, error);
        failures += spk::lut::parse_cube("LUT_1D_SIZE 3\n0 0 0\n", cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 1\n0 0 0\n", cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 nan\n", cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 x\n", cube, error);
        failures += spk::lut::parse_cube("0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 1\n", cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 0 1\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n"
                                         "1 0 0\n1 0 1\n1 1 0\n1 1 1\n", cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 2\nDOMAIN_MIN 0 0 a\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 1\n",
                                         cube, error);
        failures += spk::lut::parse_cube("LUT_3D_SIZE 300\n", cube, error);
    }
    {
        // a domain other than 0..1 is scaled in, and what lies outside it is held at its edge
        Cube cube = parsed("LUT_3D_SIZE 2\nDOMAIN_MIN 0.1 0.1 0.1\nDOMAIN_MAX 0.9 0.9 0.9\n"
                           "0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 1\n");
        const float middle[3] = {.5f, .5f, .5f}, outside[3] = {-3.f, .5f, 7.f};
        float out[3];
        spk::lut::sample(cube, middle, out);
        failures += out[0] < .499f || out[0] > .501f;
        spk::lut::sample(cube, outside, out);
        failures += out[0] != 0.f || out[2] != 1.f;
    }
    {
        // A real-world .cube advances red first, unlike the private asset baker.
        const std::string header = "\xEF\xBB\xBF# test\r\nTITLE \"import\"\r\nLUT_3D_SIZE 2 # grid\r\n";
        const std::string rows = "0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1 # end";
        Cube cube;
        auto load = [&](const std::string& s) {
            return spk::lut::parse_cube(s, cube, error, spk::lut::CubeOrder::StandardRedFastest);
        };
        const float rgb[] = {.83f, .42f, .13f};
        float out[3];
        if (load(header + rows)) {
            spk::lut::sample(cube, rgb, out);
            for (int i = 0; i < 3; ++i) failures += std::abs(out[i] - rgb[i]) > 1e-6f;
        } else ++failures;
        if (load(header + "LUT_3D_INPUT_RANGE -1 1\n" + rows)) {
            spk::lut::sample(cube, rgb, out);
            for (int i = 0; i < 3; ++i) failures += std::abs(out[i] - (rgb[i]+1)*.5f) > 1e-6f;
        } else ++failures;
        for (const char* bad : {"LUT_1D_SIZE 2\n", "LUT_3D_SIZE 2\n", "LUT_3D_INPUT_RANGE 1 1\n",
                                "DOMAIN_MIN 0 0\n", "DOMAIN_MAX 1 1 1 1\n", "unknown\n"})
            failures += load(header + bad + rows);
        for (const char* bad : {"0 0", "0 0 0 1", "0 0 +nan", "0 0 0bad", "1e37 0 0", "0.0.0 0"})
            failures += load(header + bad + rows.substr(5));
        failures += load("LUT_3D_SIZE 256\n");
    }
    section("reader");

    // Curves, Resolve shapers, integer 3DL and explicit I/O profiles.
    {
        Cube cube;
        auto load = [&](const std::string& s) {
            return spk::lut::parse_cube(s, cube, error, spk::lut::CubeOrder::StandardRedFastest);
        };
        const std::string id = "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n";
        const std::string curves = "LUT_1D_SIZE 3\nLUT_1D_INPUT_RANGE 0 2\n";
        const std::string rows = "-1 0 1\n1 2 3\n3 4 5\n";
        float in[3] = {.5f,.25f,.75f}, out[3];
        if (load(curves + rows)) {
            spk::lut::sample(cube, in, out);
            failures += cube.size != 0 || out[0] != 0 || out[1] != .5f || out[2] != 2.5f;
        } else ++failures;
        if (load(curves + "LUT_3D_INPUT_RANGE -1 3\n" + id.substr(0,14) + rows + id.substr(14))) {
            spk::lut::sample(cube, in, out);
            failures += out[0] != .25f || out[1] != .375f || out[2] != .875f;
        } else ++failures;
        failures += load("LUT_1D_INPUT_RANGE 0 1\n" + id);
        failures += load("LUT_1D_SIZE 65537\n0 0 0\n");
        failures += load(curves + "LUT_1D_INPUT_RANGE 0 2\n" + rows);
        failures += load(curves + "LUT_3D_SIZE 2\n" + rows);
        failures += load("LUT_1D_SIZE 3\nDOMAIN_MIN 0 0 0\n" + id.substr(0,14) + rows + id.substr(14));
        std::string integer;
        for (int r=0;r<4;r++) for (int g=0;g<4;g++) for (int b=0;b<4;b++)
            integer += std::to_string(1365*r)+" "+std::to_string(1365*g)+" "+std::to_string(1365*b)+"\n";
        if (load("0 341 682 1023\n"+integer)) {
            spk::lut::sample(cube, in, out);
            failures += cube.size != 4 || cube.three_dl_bits != 12;
            for (int c=0;c<3;c++) failures += std::abs(out[c]-in[c])>1e-6f;
        } else ++failures;
        failures += load("0 331 682 1023\n"+integer);
        failures += load("0 341 682 1023\n"+integer+"0 0 0\n");
        failures += load("0 341 682 1023\n"+integer.substr(6));
        failures += load("0 341 682 1023\n"+integer.substr(0,integer.size()-1)+".1\n");
        if (load(id)) {
            // Linear Rec.709 primaries to each camera profile, independent Colour 0.4.7 targets.
            const float patch[3] = {.8f,.12f,.21f};
            const float target[4][3] = {{.53259143f,.42474696f,.44029325f}, {.53399556f,.41805176f,.43184895f},
                                        {.52299144f,.41257917f,.42854082f}, {.51847123f,.39143414f,.41646027f}};
            for (int i=0;i<4;i++) {
                cube.input = i+4;
                spk::lut::stock_point(cube,patch,kIdentity,1.f,out);
                for (int c=0;c<3;c++) failures += std::abs(spk::lut::srgb_curve().encode(out[c])-target[i][c])>2e-6f;
                spk::lut::stock_point(cube,patch,kIdentity,0.f,out);
                for (int c=0;c<3;c++) failures += std::abs(out[c]-patch[c])>2e-6f;
            }
            for (int i=1;i<=3;i++) {
                cube.input = cube.output = i;
                spk::lut::stock_point(cube,patch,kIdentity,1.f,out);
                for (int c=0;c<3;c++) failures += std::abs(out[c]-patch[c])>2e-6f;
            }
        } else ++failures;
    }
    section("external tables & profiles");

    // ---- the sidecar
    {
        Cube cube;
        failures += !spk::lut::read_sidecar("", cube, error);
        failures += cube.grain.amount != 0.f || cube.grain.size != 1.f || cube.grain.agreement != 1.f || cube.monochrome;
        failures += !spk::lut::read_sidecar("{\n  \"grain\": {\"amount\": 0.8, \"size\": 1.1, \"colour\": 0.7},\n  \"monochrome\": true\n}\n", cube, error);
        failures += std::fabs(cube.grain.amount - .8f) > 1e-6f || std::fabs(cube.grain.size - 1.1f) > 1e-6f;
        // the channels agree by 0.7: one noise for the square root of that, the rest each its own
        failures += std::fabs(cube.grain.agreement - .7f) > 1e-6f || !cube.monochrome;
        failures += !spk::lut::read_sidecar("{\"grain\": {\"amount\": 0.5, \"color\": 1}, \"monochrome\": false}", cube, error);
        failures += cube.grain.agreement != 1.f || cube.monochrome || std::fabs(cube.grain.amount - .5f) > 1e-6f || cube.grain.size != 1.f;
        failures += spk::lut::read_sidecar("{\"grain\": {\"amount\": 3}}", cube, error);
        failures += spk::lut::read_sidecar("{\"grain\": {\"size\": \"coarse\"}}", cube, error);
        failures += spk::lut::read_sidecar("{\"grain\": {\"colour\": 1.5}}", cube, error);
        failures += spk::lut::read_sidecar("{\"grain\": {\"amount\": -1}}", cube, error);
    }
    section("sidecar");

    // ---- the sampler
    {
        const Cube identity = parsed(cube_text(5, [](float r, float g, float b, int c) { return c == 0 ? r : c == 1 ? g : b; }));
        std::mt19937 random(7);
        std::uniform_real_distribution<float> unit(0.f, 1.f);
        float in[3], out[3];
        for (int i = 0; i < 2000; ++i) {
            for (int c = 0; c < 3; ++c) in[c] = unit(random);
            spk::lut::sample(identity, in, out);
            for (int c = 0; c < 3; ++c) failures += std::fabs(out[c] - in[c]) > 1e-6f;
        }
        // a linear function of the cube's coordinates is reproduced at every point
        const Cube linear = parsed(cube_text(3, [](float r, float g, float b, int c) {
            return c == 0 ? .2f * r + .3f * g + .1f : c == 1 ? .5f * b + .2f : .7f * r + .1f * g + .1f * b + .05f;
        }));
        for (int i = 0; i < 2000; ++i) {
            for (int c = 0; c < 3; ++c) in[c] = unit(random);
            spk::lut::sample(linear, in, out);
            failures += std::fabs(out[0] - (.2f * in[0] + .3f * in[1] + .1f)) > 1e-5f;
            failures += std::fabs(out[1] - (.5f * in[2] + .2f)) > 1e-5f;
            failures += std::fabs(out[2] - (.7f * in[0] + .1f * in[1] + .1f * in[2] + .05f)) > 1e-5f;
        }
        // a smooth cube is sampled smoothly across the cells' faces
        const Cube smooth = parsed(cube_text(5, [](float r, float g, float b, int c) {
            return c == 0 ? r * g : c == 1 ? g * b : b * r;
        }));
        float previous[3] = {0, 0, 0};
        for (int i = 0; i <= 4000; ++i) {
            const float at[3] = {float(i) / 4000, .37f, .61f};
            spk::lut::sample(smooth, at, out);
            if (i) for (int c = 0; c < 3; ++c) failures += std::fabs(out[c] - previous[c]) > 2e-3f;
            for (int c = 0; c < 3; ++c) previous[c] = out[c];
        }
    }
    section("sampler");

    // ---- one scene pixel through a cube, at an intensity
    {
        const Cube identity = parsed(cube_text(17, [](float r, float g, float b, int c) { return c == 0 ? r : c == 1 ? g : b; }));
        float out[3];
        for (float v : {0.f, .0031308f, .18f, .5f, 1.f}) {
            const float grey[3] = {v, v, v};
            spk::lut::stock_point(identity, grey, kIdentity, 1.f, out);
            for (int c = 0; c < 3; ++c) failures += std::fabs(out[c] - v) > 2e-5f;
        }
        // outside the cube's range the picture is clipped, as it is with no film at all
        const float outside[3] = {-.5f, 2.f, .5f};
        spk::lut::stock_point(identity, outside, kIdentity, 1.f, out);
        failures += out[0] != 0.f || std::fabs(out[1] - 1.f) > 2e-6f || std::fabs(out[2] - .5f) > 2e-5f;
        float to_p3[9];
        spk::lut::to_output_matrix("Display P3", to_p3);
        const float mid_grey[3] = {.18f, .18f, .18f};
        spk::lut::stock_point(identity, mid_grey, to_p3, 1.f, out);
        // neutral grey stays D65 in P3: its XYZ is the sRGB one. The engine's sRGB
        // matrix is rounded to four decimals, so the round trip is close, not exact.
        const auto& p3 = spk::output_color_space("Display P3");
        const auto& srgb = spk::output_color_space("sRGB");
        for (int k = 0; k < 3; ++k) {
            const double expected = .18 * (srgb.to_xyz.m[3 * k] + srgb.to_xyz.m[3 * k + 1] + srgb.to_xyz.m[3 * k + 2]);
            const double actual = p3.to_xyz.m[3 * k] * out[0] + p3.to_xyz.m[3 * k + 1] * out[1] + p3.to_xyz.m[3 * k + 2] * out[2];
            failures += std::fabs(expected - actual) > 5e-4;
        }
        bool threw = false;
        try { spk::lut::to_output_matrix("No Such Space", to_p3); } catch (const std::string&) { threw = true; }
        failures += !threw;

        // the intensity is a blend in linear light between the bare scene and the look
        const Cube quarter = parsed(cube_text(2, [](float, float, float, int) { return .25f; }));
        const float scene[3] = {.18f, .5f, .04f};
        float bare[3], whole[3], half[3], beyond[3];
        spk::lut::stock_point(identity, scene, kIdentity, 1.f, bare);
        spk::lut::stock_point(quarter, scene, kIdentity, 1.f, whole);
        spk::lut::stock_point(quarter, scene, kIdentity, 0.f, out);
        for (int c = 0; c < 3; ++c) failures += std::fabs(out[c] - bare[c]) > 1e-6f;
        spk::lut::stock_point(quarter, scene, kIdentity, .5f, half);
        for (int c = 0; c < 3; ++c) {
            failures += std::fabs(half[c] - (bare[c] + whole[c]) / 2) > 2e-5f;
            const float expected = spk::output_decode(.25f, "sRGB");
            failures += std::fabs(whole[c] - expected) > 2e-5f;
        }
        spk::lut::stock_point(quarter, scene, kIdentity, 1.5f, beyond);
        for (int c = 0; c < 3; ++c)
            failures += std::fabs(beyond[c] - std::clamp(bare[c] + 1.5f * (whole[c] - bare[c]), 0.f, 1.f)) > 3e-5f;
    }
    section("stock point");

    // ---- the grain
    {
        spk::lut::Grain grain{1.0f, 1.0f, 1.0f};
        const float mid = spk::output_decode(.5f, "sRGB");
        const auto flat = grained(mid, grain, 1.f, 35.f, 7, 3000);
        const auto again = grained(mid, grain, 1.f, 35.f, 7, 3000);
        const auto other = grained(mid, grain, 1.f, 35.f, 8, 3000);
        const auto finer = grained(mid, grain, 1.f, 120.f, 7, 3000);
        const auto m = moments(flat);
        // at this grey the grain of amount 1 reaches 16 % of the light as a standard deviation
        const double reach = 4 * mid * (1 - mid);
        std::printf("  grain at grey %.4f: mean %.5f, deviation %.5f (expected %.5f)\n", mid, m.first, m.second, mid * .16 * reach);
        failures += std::fabs(m.first - mid) > 3e-3;
        failures += std::fabs(m.second - mid * .16 * reach) > .2 * (mid * .16 * reach);
        // the same seed gives the same grain, another another
        failures += flat != again;
        failures += flat == other;
        // neighbouring pixels differ more the finer the grain is: a larger frame's is finer
        double step = 0, fine_step = 0;
        for (size_t i = 0; i < flat.size(); ++i) {
            if (i % 256 != 255) step += std::fabs(flat[i] - flat[i + 1]);
            if (i % 256 != 255) fine_step += std::fabs(finer[i] - finer[i + 1]);
        }
        std::printf("  neighbouring difference: 35 mm %.5f, 120 mm %.5f\n", step / flat.size(), fine_step / flat.size());
        failures += !(fine_step > step * 1.5);
        // black and white show none
        failures += moments(grained(0.f, grain, 1.f, 35.f, 7, 3000)).second != 0;
        failures += moments(grained(1.f, grain, 1.f, 35.f, 7, 3000)).second != 0;
        failures += moments(grained(mid, grain, 0.f, 35.f, 7, 3000)).second != 0;
        failures += moments(grained(mid, spk::lut::Grain{0.f, 1.f, 1.f}, 1.f, 35.f, 7, 3000)).second != 0;

        // a colour stock's channels agree by the sidecar's share
        spk::lut::Grain colour{1.0f, 1.0f, .7f};
        std::vector<float> planes[3];
        for (auto& plane : planes) plane.assign(256 * 256, mid);
        float* channels[3] = {planes[0].data(), planes[1].data(), planes[2].data()};
        spk::lut::apply_grain(colour, 1.f, 35.f, 3000, 11, channels, 256, 256, kNever);
        double covariance = 0;
        const auto a = moments(planes[0]), b = moments(planes[1]);
        for (size_t i = 0; i < planes[0].size(); ++i) covariance += (planes[0][i] - a.first) * (planes[1][i] - b.first);
        const double agreement = covariance / planes[0].size() / (a.second * b.second);
        std::printf("  channels' agreement %.3f (expected 0.700)\n", agreement);
        failures += std::fabs(agreement - .7) > .06;
        // one noise for every channel: a monochrome stock keeps grey grey
        std::vector<float> same[3];
        for (auto& plane : same) plane.assign(256 * 256, mid);
        float* grey[3] = {same[0].data(), same[1].data(), same[2].data()};
        spk::lut::apply_grain(grain, 1.f, 35.f, 3000, 11, grey, 256, 256, kNever);
        for (size_t i = 0; i < same[0].size(); ++i) failures += same[0][i] != same[1][i] || same[1][i] != same[2][i];
    }
    section("grain");

    // PrintOrder: old pointwise blocks must not inherit a previous photo's tail.
    {
        float look[20]{};
        look[15] = 2; look[16] = 1; look[17] = 2; look[18] = .75f; look[19] = 1;
        spk::LutTextureParams t;
        failures += !spk::lut::decode_look(look, 20, t) || !t.enabled || t.grain != 2 || t.halation != .75f || t.paper != 1;
        failures += !spk::lut::decode_look(look, 16, t) || t.enabled || t.grain || t.halation || t.paper;
        for (int count : {15, 17, 18, 19, 21}) failures += spk::lut::decode_look(look, count, t);
        look[16] = 0;
        failures += !spk::lut::decode_look(look, 20, t) || t.enabled;
        look[13] = std::numeric_limits<float>::infinity();
        failures += spk::lut::decode_look(look, 16, t);
        look[13] = 35;
        for (int i = 15; i < 20; ++i) {
            const float saved = look[i];
            for (float bad : {-.01f, (i == 16 ? .5f : i == 19 ? 1.01f : 2.01f), std::numeric_limits<float>::quiet_NaN()}) {
                look[i] = bad;
                failures += spk::lut::decode_look(look, 20, t);
            }
            look[i] = saved;
        }
    }
    section("LUT look 16/20");

    {
        constexpr int w = 65, h = 49, mid = (h / 2) * w + w / 2;
        using Image = std::array<std::vector<float>, 3>;
        Image grey;
        for (auto& v : grey) v.assign(w * h, .35f);
        Cube cube;
        cube.grain = {.8f, 1.1f, .7f};
        spk::RenderParams p;
        p.seed = 17;
        const auto render = [&](Image im) {
            float* rgb[] = {im[0].data(), im[1].data(), im[2].data()};
            failures += !spk::lut::apply_texture_finish(cube, p, rgb, w, h, p.film_format_mm, kNever);
            return im;
        };
        Image legacy = grey;
        float* rgb[] = {legacy[0].data(), legacy[1].data(), legacy[2].data()};
        failures += !spk::lut::apply_grain(cube.grain, p.grain_amount, p.film_format_mm, w, p.seed, rgb, w, h, kNever);
        failures += legacy == grey || render(grey) != legacy;
        p.lut_texture = {false, 2, 2, 1};
        failures += render(grey) != legacy;
        p.lut_texture = {true, 0, 0, 0};
        failures += render(grey) != grey;
        p.lut_texture.grain = 1;
        const auto grain = render(grey);
        p.grain_active = false;
        cube.grain = {};
        failures += grain == grey || grain != render(grey) || grain[0] != grain[1] || grain[0] != grain[2];
        ++p.seed;
        failures += grain == render(grey);
        // Full-strength grain on a coloured strip, including the blurred path.
        Image strip;
        for (int c = 0; c < 3; ++c) strip[c].assign(4096, .125f * (1 << c));
        float* line[] = {strip[0].data(), strip[1].data(), strip[2].data()};
        p.lut_texture.grain = 2;
        failures += !spk::lut::apply_texture_finish(cube, p, line, 4096, 1, 35.f, kNever);
        for (int x = 0; x < 4096; ++x)
            failures += !(line[0][x] >= 0 && line[1][x] == 2 * line[0][x] && line[2][x] == 4 * line[0][x]);
        p.lut_texture = {true, 0, 1, 0};
        Image point;
        for (auto& v : point) { v.assign(w * h, 0); v[mid] = 1; }
        const auto halo = render(point);
        const int n = mid - 1;
        failures += !(halo[0][n] > halo[1][n] && halo[1][n] > halo[2][n] && halo[2][n] > 0);
        failures += halo[0][0] != 0 || halo[0][mid] != 1 || render(grey) != grey;
        for (auto& v : point) v.assign(w * h, .8f);
        failures += render(point) != point;
        cube.size = 2;
        cube.rgb.assign(24, .35f);
        failures += !spk::lut::neutral_output_grid(cube);
        cube.rgb.back() = .37f;
        failures += spk::lut::neutral_output_grid(cube);
        cube.monochrome = true;
        const auto mono = render(point);
        failures += mono[0][n] <= 0 || mono[0] != mono[1] || mono[0] != mono[2];
        p.lut_texture = {true, 0, 0, 1};
        for (auto& v : grey) { v[0] = 0; v[1] = .15f; v[2] = .8f; v[3] = 1; }
        const auto paper = render(grey);
        failures += !(paper[0][1] > .15f && paper[0][2] < .8f) || paper[0][0] != 0 || paper[0][3] != 1;
        failures += paper[0] != paper[1] || paper[0] != paper[2];
        failures += spk::lut::apply_texture_finish(cube, p, rgb, w, h, 35.f, [] { return true; });
    }
    section("LUT photo texture");

    // ---- the library and the names
    {
        spk::lut::Library library;
        failures += !library.add("lut:a", cube_text(2, [](float, float, float, int) { return .5f; }), "", error);
        failures += !library.get("lut:a") || library.get("lut:b") != nullptr;
        failures += !library.add("lut:a", cube_text(3, [](float, float, float, int) { return .25f; }), "{\"grain\": {\"amount\": 1.4}}", error);
        failures += !library.get("lut:a") || library.get("lut:a")->size != 3 || std::fabs(library.get("lut:a")->grain.amount - 1.4f) > 1e-6f;
        failures += library.add("lut:c", "LUT_3D_SIZE 2\n", "", error);
        failures += library.add("lut:d", cube_text(2, [](float, float, float, int) { return .5f; }), "{\"grain\": {\"amount\": 9}}", error);
        failures += library.ids().size() != 1;
        library.remove("lut:a");
        failures += library.get("lut:a") != nullptr;
        failures += spk::lut::name_from_stem("faded_film") != "Faded Film" ||
                    spk::lut::name_from_stem("teal-and-orange") != "Teal And Orange" ||
                    spk::lut::name_from_stem("a__b-") != "A B";
        failures += !spk::lut::valid_stem("faded_film-2") || spk::lut::valid_stem("Faded Film") ||
                    spk::lut::valid_stem("../x") || spk::lut::valid_stem("");
        failures += !spk::lut::is_lut_stock("lut:x") || spk::lut::is_lut_stock("kodak_portra_400");
    }
    section("library and names");

    // ---- the three cubes a LUT stock bakes
    {
        const Cube swap = parsed(cube_text(4, [](float r, float g, float b, int c) { return c == 0 ? b : c == 1 ? g : r; }));
        lt::VideoLut video, preview, photo;
        const auto point = [&](const float* in, float* out) { spk::lut::stock_point(swap, in, kIdentity, 1.f, out); };
        float grade[lt::kGradeFloats];
        lt::neutral_grade(grade);
        failures += !lt::bake_video_cube_from_point(17, grade, point, video, error);
        failures += !lt::bake_preview_cube_from_point(17, point, preview, error);
        failures += !lt::bake_photo_preview_cube_from_point(17, point, photo, error);
        failures += lt::bake_photo_preview_cube_from_point(7, point, photo, error);   // 7 is too small
        // red and blue are exchanged, so the cube's grey diagonal keeps grey
        const size_t middle = (((size_t)8 * 17 + 8) * 17 + 8) * 3;
        for (const lt::VideoLut* lut : {&video, &preview, &photo}) {
            failures += lut->size != 17 || lut->rgb.size() != (size_t)17 * 17 * 17 * 3;
            failures += std::fabs(lut->rgb[middle] - lut->rgb[middle + 2]) > 1e-5f;
            for (float v : lut->rgb) failures += !std::isfinite(v) || v < -1e-6f || v > 1.f + 1e-6f;
        }
        // the recording cube takes encoded sRGB in: a mid-grey code gives linear 0.214
        failures += std::fabs(video.rgb[middle] - spk::output_decode(8.f / 16, "sRGB")) > 1e-4f;
        // The viewfinder's midpoint is scene-linear 0.0625. Photo v2 gives
        // most samples to positive light, with a separate, exact black node.
        failures += std::fabs(preview.rgb[middle] - (std::exp2(12.f) - 1.f) / 65536.f) > 2e-5f;
        const size_t photo_black = (((size_t)4 * 17 + 4) * 17 + 4) * 3;
        failures += photo.rgb[photo_black] != 0.f;
        failures += std::fabs(photo.rgb[middle] - lt::photo_preview_unshape(.5f)) > 1e-4f;
        // at no intensity the cube is the bare scene: each node its own code, decoded
        lt::VideoLut bare;
        failures += !lt::bake_video_cube_from_point(17, grade, [&](const float* in, float* out) {
            spk::lut::stock_point(swap, in, kIdentity, 0.f, out); }, bare, error);
        for (int r = 0; r < 17; ++r) for (int g = 0; g < 17; ++g) for (int b = 0; b < 17; ++b) {
            const float at[3] = {float(r) / 16, float(g) / 16, float(b) / 16};
            const size_t i = (((size_t)r * 17 + g) * 17 + b) * 3;
            for (int c = 0; c < 3; ++c) failures += std::fabs(bare.rgb[i + c] - lt::video_decode(at[c])) > 2e-5f;
        }
    }
    section("preview cubes");

    std::printf("LUT_STOCK_FAILURES %d\n", failures);
    return failures ? 1 : 0;
}
