# Native HEIF / AVIF decoders

Pinned, unchanged upstream source archives; CMake verifies SHA-256 before extraction.

| Project | Source | License / linking |
| --- | --- | --- |
| libheif 1.23.7 | https://github.com/strukturag/libheif/tree/v1.23.7 | LGPL-3.0-or-later, shared `libheif.so` |
| libde265 1.1.3 | https://github.com/strukturag/libde265/tree/v1.1.3 | LGPL-3.0-or-later, shared `libde265.so` |
| libavif 1.3.0 | https://github.com/AOMediaCodec/libavif/tree/v1.3.0 | BSD-2-Clause, static |
| libaom 3.13.1 | https://aomedia.googlesource.com/aom/+/refs/tags/v3.13.1 | BSD-2-Clause and Alliance for Open Media patent license, static |

Licenses are retained in the archives and packaged in `engine/src/main/assets/licenses/HEIF-AVIF`.
The LGPL libraries remain separate shared objects; the source archives, CMake configuration
and app source provide the materials to rebuild and replace them in a locally built APK.
No encoders, network fetch, dynamically downloaded plugins or external services are used.

Build using the repository's Gradle wrapper and configured Android NDK, for example
`gradlew :engine:buildCMakeDebug[arm64-v8a]`. Both supported ABIs are built by
`gradlew :app:assembleDebug`. ARM64 enables NEON; x86_64 uses portable libaom C
and SSE libde265 without requiring NASM on the build host.

One configure-time edit to the extracted libde265 CMakeLists changes its unused
`dist` target to `spk_de265_dist`, avoiding a collision with libtiff. Codec source
is unchanged. No source archive is modified.

The integration consumes native planar 8–16bit samples and reconstructs linear
float32 RGB itself, avoiding convenience RGB conversions that clamp YUV or
convert HDR to SDR. PQ uses 203 cd/m² reference white; HLG uses a 1000 cd/m²
reference display. ISO gain maps are reconstructed from file metadata; Apple
gain-map headroom and its gain curve follow Apple's published HDR algorithm.

References:

- https://developer.apple.com/documentation/appkit/images_and_pdf/applying_apple_hdr_effect_to_your_photos
- https://github.com/google/skia/blob/main/src/codec/SkExif.cpp
- https://github.com/google/skia/blob/main/src/shaders/SkGainmapShader.cpp
- https://github.com/AOMediaCodec/libavif/blob/v1.3.0/src/read.c

Apple MakerNote field interpretation follows the published algorithm, independently
implemented here. No Skia source is linked or bundled.
