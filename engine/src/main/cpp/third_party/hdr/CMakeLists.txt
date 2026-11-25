# Locally bundled, unmodified source archives. No network access during an APK build.
include(FetchContent)
include(ExternalProject)
if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()
FetchContent_Declare(spektra_jpeg_sources
    URL "${CMAKE_CURRENT_LIST_DIR}/libjpeg-turbo-3.1.3.tar.gz"
    URL_HASH SHA256=3a13a5ba767dc8264bc40b185e41368a80d5d5f945944d1dbaa4b2fb0099f4e5)
FetchContent_Declare(spektra_uhdr_sources
    URL "${CMAKE_CURRENT_LIST_DIR}/libultrahdr-2.0.2.tar.gz"
    URL_HASH SHA256=aa8d193bb887c348c419780511dd03b374f4e07af8812b6d3f80c8537cf1ef2c)
FetchContent_Populate(spektra_jpeg_sources)
FetchContent_Populate(spektra_uhdr_sources)

set(jpeg_build "${CMAKE_CURRENT_BINARY_DIR}/hdr-jpeg")
set(jpeg_lib "${jpeg_build}/${CMAKE_STATIC_LIBRARY_PREFIX}turbojpeg${CMAKE_STATIC_LIBRARY_SUFFIX}")
ExternalProject_Add(spektra_jpeg_build
    SOURCE_DIR "${spektra_jpeg_sources_SOURCE_DIR}"
    BINARY_DIR "${jpeg_build}"
    CMAKE_ARGS
        "-DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}"
        "-DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}"
        "-DANDROID_ABI=${ANDROID_ABI}" "-DANDROID_PLATFORM=${ANDROID_PLATFORM}"
        "-DCMAKE_BUILD_TYPE=Release" -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        -DENABLE_SHARED=OFF -DENABLE_STATIC=ON -DWITH_TOOLS=OFF -DWITH_TESTS=OFF
    BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target turbojpeg-static
    BUILD_BYPRODUCTS "${jpeg_lib}"
    INSTALL_COMMAND "")

# TurboJPEG contains the libjpeg symbols too. Use the same archive for both APIs.
set(JPEG_LIBRARY "${jpeg_lib}")
set(JPEG_INCLUDE_DIR "${spektra_jpeg_sources_SOURCE_DIR}/src")
set(UHDR_BUILD_EXAMPLES OFF)
set(UHDR_ENABLE_INSTALL OFF)
set(UHDR_ENABLE_HEIF OFF)
add_subdirectory("${spektra_uhdr_sources_SOURCE_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/hdr-uhdr" EXCLUDE_FROM_ALL)
add_dependencies(core spektra_jpeg_build)
target_include_directories(core PRIVATE "${jpeg_build}")
add_library(spektra_hdr INTERFACE)
target_link_libraries(spektra_hdr INTERFACE core "${jpeg_lib}")
target_include_directories(spektra_hdr INTERFACE "${JPEG_INCLUDE_DIR}" "${jpeg_build}"
    "${spektra_uhdr_sources_SOURCE_DIR}/lib/include")
