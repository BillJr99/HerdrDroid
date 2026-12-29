# Builds libzstdpatch.so: the zstd prefix-mode reader the 2.3.10 updater bundles.
#
# The zstd source is not committed; tools/build-zstd-patch.sh downloads the release into
# ./zstd-lib and runs this file for each Android ABI. 16 KB segments keep the library loadable
# on the 16 KB page size devices Android 15 introduced.
cmake_minimum_required(VERSION 3.22)
project(zstdpatch C ASM)

set(ZSTD_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/zstd-lib" CACHE PATH "zstd lib source")
set(ZSTD ${ZSTD_SOURCE_DIR})
file(GLOB ZSTD_COMMON ${ZSTD}/common/*.c)
file(GLOB ZSTD_DECOMPRESS ${ZSTD}/decompress/*.c)
set(SRCS zstd_patch.c ${ZSTD_COMMON} ${ZSTD_DECOMPRESS})
if(ANDROID_ABI STREQUAL "x86_64")
  list(APPEND SRCS ${ZSTD}/decompress/huf_decompress_amd64.S)
endif()

add_library(zstdpatch SHARED ${SRCS})
target_include_directories(zstdpatch PRIVATE ${ZSTD} ${ZSTD}/common ${ZSTD}/decompress)
target_compile_definitions(zstdpatch PRIVATE ZSTD_STATIC_LINKING_ONLY=1)
target_link_options(zstdpatch PRIVATE "-Wl,-z,max-page-size=16384")
set_target_properties(zstdpatch PROPERTIES C_STANDARD 99)
