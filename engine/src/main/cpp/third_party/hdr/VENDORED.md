# Bundled JPEG / Ultra HDR sources

| Project | Upstream source archive | License |
| --- | --- | --- |
| libultrahdr 2.0.2 | https://codeload.github.com/google/libultrahdr/tar.gz/refs/tags/v2.0.2 | MIT (also distributed upstream under Apache-2.0); bundled third-party notices and gain map patent license are retained in the archive |
| libjpeg-turbo 3.1.3 | https://codeload.github.com/libjpeg-turbo/libjpeg-turbo/tar.gz/refs/tags/3.1.3 | IJG, modified BSD and zlib licenses, as described by the upstream `LICENSE.md` |

The archives are unchanged from upstream. `CMakeLists.txt` pins their SHA-256 hashes and builds them locally for each Android ABI. The app uses libultrahdr to locate the two JPEGs and parse the gain map metadata. TurboJPEG decodes both images, using scaled IDCT for proxies. Spektramat reconstructs into its unclipped float32 editing buffer.
