cmake_minimum_required(VERSION 3.22.1)
project(rarmob C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

file(READ "${CMAKE_CURRENT_SOURCE_DIR}/versions.json" VERSIONS_JSON)
string(JSON LIBARCHIVE_VERSION GET "${VERSIONS_JSON}" libarchive version)
set(LIBARCHIVE_SOURCE_DIR
    "${CMAKE_CURRENT_SOURCE_DIR}/third_party/libarchive-${LIBARCHIVE_VERSION}")

if(NOT EXISTS "${LIBARCHIVE_SOURCE_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "libarchive ${LIBARCHIVE_VERSION} source not found at ${LIBARCHIVE_SOURCE_DIR}. "
        "Run scripts/fetch-native.sh before building.")
endif()

# Phase 1 uses libarchive with only the NDK's zlib. Optional third-party codecs
# and crypto backends stay disabled to keep the APK small and the attack surface
# limited. They are enabled explicitly in later phases with pinned sources.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_TEST OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(ENABLE_TAR OFF CACHE BOOL "" FORCE)
set(ENABLE_CPIO OFF CACHE BOOL "" FORCE)
set(ENABLE_CAT OFF CACHE BOOL "" FORCE)
set(ENABLE_UNZIP OFF CACHE BOOL "" FORCE)
set(ENABLE_ZLIB ON CACHE BOOL "" FORCE)
set(ENABLE_BZip2 OFF CACHE BOOL "" FORCE)
set(ENABLE_LZMA OFF CACHE BOOL "" FORCE)
set(ENABLE_LZ4 OFF CACHE BOOL "" FORCE)
set(ENABLE_ZSTD OFF CACHE BOOL "" FORCE)
set(ENABLE_LZO OFF CACHE BOOL "" FORCE)
set(ENABLE_LIBB2 OFF CACHE BOOL "" FORCE)
set(ENABLE_OPENSSL OFF CACHE BOOL "" FORCE)
set(ENABLE_MBEDTLS OFF CACHE BOOL "" FORCE)
set(ENABLE_NETTLE OFF CACHE BOOL "" FORCE)
set(ENABLE_MD OFF CACHE BOOL "" FORCE)
set(ENABLE_CNG OFF CACHE BOOL "" FORCE)
set(ENABLE_ICONV OFF CACHE BOOL "" FORCE)
set(ENABLE_XATTR OFF CACHE BOOL "" FORCE)
set(ENABLE_ACL OFF CACHE BOOL "" FORCE)
set(ENABLE_LIBXML2 OFF CACHE BOOL "" FORCE)
set(ENABLE_BSDXML OFF CACHE BOOL "" FORCE)
set(ENABLE_EXPAT OFF CACHE BOOL "" FORCE)
set(ENABLE_WIN32_XMLLITE OFF CACHE BOOL "" FORCE)
set(ENABLE_PCREPOSIX OFF CACHE BOOL "" FORCE)
set(ENABLE_PCRE2POSIX OFF CACHE BOOL "" FORCE)
set(ENABLE_LIBGCC OFF CACHE BOOL "" FORCE)

add_subdirectory(
    "${LIBARCHIVE_SOURCE_DIR}"
    "${CMAKE_CURRENT_BINARY_DIR}/libarchive"
    EXCLUDE_FROM_ALL)

add_library(rarmob SHARED rarmob_jni.c)
target_compile_definitions(rarmob PRIVATE _FILE_OFFSET_BITS=64)
target_compile_options(rarmob PRIVATE
    -Wall
    -Wextra
    -Werror
    -Os
    -fvisibility=hidden
    -fstack-protector-strong)
target_link_options(rarmob PRIVATE
    -Wl,--gc-sections
    -Wl,-z,relro
    -Wl,-z,now
    -Wl,--exclude-libs,ALL)
target_link_libraries(rarmob PRIVATE archive_static z)
