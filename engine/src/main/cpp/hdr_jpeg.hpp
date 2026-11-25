#pragma once

#include "engine_image.hpp"

namespace spk::android_io {
bool hdr_jpeg_probe(const std::string& path, int& width, int& height, std::string& error);
bool hdr_jpeg_decode(const std::string& path, int max_edge, LinearImage& out, std::string& error);
}
