#pragma once
#include "engine_image.hpp"
namespace spk::android_io {
bool cicp_linear(std::vector<float>& rgb, int primaries, int transfer, std::string& error);
bool heif_probe(const std::string& path, bool avif, int& w, int& h, std::string& error);
bool heif_decode(const std::string& path, bool avif, int edge, LinearImage& out, std::string& error);
}
