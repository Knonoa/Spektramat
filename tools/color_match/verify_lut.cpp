// Small host bridge for match.py. Binary stdin/stdout: native little-endian float32.
// --cube: sRGB triples in, sRGB triples out, 100% LUT, no extra photo adjustments.
// --rgb8: same path for full-resolution encoded RGB bytes.
// --basis: read the project's engine.bin and export wavelength + three basis values.
#include "lut_stock.hpp"
#include "reference_stock.hpp"
#include <array>
#include <bit>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <type_traits>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#endif

namespace fs = std::filesystem;
static_assert(sizeof(float) == 4 && std::endian::native == std::endian::little);

static std::string readFile(const fs::path& path, size_t limit) {
    const auto n = fs::file_size(path);
    if (!n || n > limit) throw std::runtime_error("file size outside supported range");
    std::string bytes(static_cast<size_t>(n), '\0');
    if (!std::ifstream(path, std::ios::binary).read(bytes.data(), bytes.size()))
        throw std::runtime_error("short input");
    return bytes;
}

static void exportBasis(const fs::path& path) {
    const auto raw = readFile(path, 64u << 20);
    spk::EngineData data;
    spk::load_engine_data(reinterpret_cast<const uint8_t*>(raw.data()), raw.size(), data);
    if (data.n_wl != spk::reference::bands || data.mallett_basis.size() != data.wavelengths.size() * 3)
        throw std::runtime_error("missing Mallett basis");
    for (size_t i = 0; i < data.wavelengths.size(); ++i) {
        std::cout.write(reinterpret_cast<const char*>(&data.wavelengths[i]), sizeof(float));
        std::cout.write(reinterpret_cast<const char*>(&data.mallett_basis[3*i]), 3 * sizeof(float));
    }
}

template<typename T>
static void verify(const fs::path& path) {
    spk::lut::Cube cube;
    std::string error;
    if (!spk::lut::parse_cube(readFile(path, 16u << 20), cube, error,
                              spk::lut::CubeOrder::StandardRedFastest)) throw error;
    float matrix[9];
    spk::lut::to_output_matrix("sRGB", matrix);
    const auto& curve = spk::lut::srgb_curve();
    constexpr float scale = std::is_same_v<T, uint8_t> ? 255.0f : 1.0f;
    std::array<T, 4096 * 3> chunk{};
    bool any = false;
    while (std::cin.read(reinterpret_cast<char*>(chunk.data()), sizeof chunk) || std::cin.gcount()) {
        const auto bytes = std::cin.gcount();
        if (bytes % (3 * sizeof(T))) throw std::runtime_error("incomplete RGB triple");
        any = true;
        for (size_t i = 0; i < bytes / sizeof(T); i += 3) {
            float scene[3], out[3];
            for (int c = 0; c < 3; ++c) {
                const float v = chunk[i+c] / scale;
                if (!(v >= 0 && v <= 1)) throw std::runtime_error("invalid sRGB input");
                scene[c] = curve.decode(v);
            }
            spk::lut::stock_point(cube, scene, matrix, 1.0f, out);
            for (int c = 0; c < 3; ++c) {
                const float code = curve.encode(out[c]);
                if constexpr (std::is_same_v<T, uint8_t>) chunk[i+c] = static_cast<T>(std::lround(code * scale));
                else chunk[i+c] = code;
            }
        }
        std::cout.write(reinterpret_cast<char*>(chunk.data()), bytes);
    }
    if (!any || !std::cin.eof()) throw std::runtime_error("bad or empty input");
}

#ifdef _WIN32
int wmain(int argc, wchar_t** argv) try {
    _setmode(_fileno(stdin), _O_BINARY);
    _setmode(_fileno(stdout), _O_BINARY);
#else
int main(int argc, char** argv) try {
#endif
    if (argc == 3 && fs::path(argv[1]) == "--cube") verify<float>(argv[2]);
    else if (argc == 3 && fs::path(argv[1]) == "--rgb8") verify<uint8_t>(argv[2]);
    else if (argc == 3 && fs::path(argv[1]) == "--basis") exportBasis(argv[2]);
    else throw std::runtime_error("usage: verify_lut (--cube | --rgb8) table.cube  |  --basis engine.bin");
    return std::cout.flush() ? 0 : 1;
} catch (const std::string& s) {
    std::cerr << s << '\n'; return 1;
} catch (const std::exception& e) {
    std::cerr << e.what() << '\n'; return 1;
}
