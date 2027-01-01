cmake_minimum_required(VERSION 3.22.1)
project(rarmob LANGUAGES C CXX ASM)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

file(READ "${CMAKE_CURRENT_SOURCE_DIR}/versions.json" VERSIONS_JSON)
string(JSON LIBARCHIVE_VERSION GET "${VERSIONS_JSON}" libarchive version)
string(JSON UNRAR_VERSION GET "${VERSIONS_JSON}" unrar version)
string(JSON PLZMA_VERSION GET "${VERSIONS_JSON}" plzmasdk version)
string(JSON BZIP2_VERSION GET "${VERSIONS_JSON}" bzip2 version)
string(JSON XZ_VERSION GET "${VERSIONS_JSON}" xz version)
string(JSON ZSTD_VERSION GET "${VERSIONS_JSON}" zstd version)
string(JSON MBEDTLS_VERSION GET "${VERSIONS_JSON}" mbedtls version)

set(THIRD_PARTY_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party")
set(LIBARCHIVE_SOURCE_DIR "${THIRD_PARTY_DIR}/libarchive-${LIBARCHIVE_VERSION}")
set(UNRAR_SOURCE_DIR "${THIRD_PARTY_DIR}/unrar-${UNRAR_VERSION}")
set(PLZMA_SOURCE_DIR "${THIRD_PARTY_DIR}/plzmasdk-${PLZMA_VERSION}")
set(BZIP2_SOURCE_DIR "${THIRD_PARTY_DIR}/bzip2-${BZIP2_VERSION}")
set(XZ_SOURCE_DIR "${THIRD_PARTY_DIR}/xz-${XZ_VERSION}")
set(ZSTD_SOURCE_DIR "${THIRD_PARTY_DIR}/zstd-${ZSTD_VERSION}")
set(MBEDTLS_SOURCE_DIR "${THIRD_PARTY_DIR}/mbedtls-${MBEDTLS_VERSION}")

foreach(required_dir
        "${LIBARCHIVE_SOURCE_DIR}"
        "${UNRAR_SOURCE_DIR}"
        "${PLZMA_SOURCE_DIR}"
        "${BZIP2_SOURCE_DIR}"
        "${XZ_SOURCE_DIR}"
        "${ZSTD_SOURCE_DIR}"
        "${MBEDTLS_SOURCE_DIR}")
    if(NOT IS_DIRECTORY "${required_dir}")
        message(FATAL_ERROR
            "Missing native source ${required_dir}. Run scripts/fetch-native.sh first.")
    endif()
endforeach()

set(DEPS_PREFIX "${CMAKE_CURRENT_SOURCE_DIR}/deps/${ANDROID_ABI}")
if(NOT EXISTS "${DEPS_PREFIX}/lib/libbz2.a" OR
   NOT EXISTS "${DEPS_PREFIX}/lib/liblzma.a" OR
   NOT EXISTS "${DEPS_PREFIX}/lib/libzstd.a" OR
   NOT EXISTS "${DEPS_PREFIX}/lib/libmbedcrypto.a")
    message(FATAL_ERROR
        "Missing native dependencies in ${DEPS_PREFIX}. Run scripts/build-native-deps.sh first.")
endif()

# Allow find_package/find_library to locate the cross-compiled dependencies in
# the per-ABI prefix as well as the NDK sysroot.
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE BOTH)
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)
list(APPEND CMAKE_PREFIX_PATH "${DEPS_PREFIX}")

set(BZIP2_INCLUDE_DIR "${DEPS_PREFIX}/include" CACHE PATH "" FORCE)
set(BZIP2_LIBRARY_RELEASE "${DEPS_PREFIX}/lib/libbz2.a" CACHE FILEPATH "" FORCE)
set(LIBLZMA_INCLUDE_DIR "${DEPS_PREFIX}/include" CACHE PATH "" FORCE)
set(LIBLZMA_LIBRARY "${DEPS_PREFIX}/lib/liblzma.a" CACHE FILEPATH "" FORCE)
set(ZSTD_INCLUDE_DIR "${DEPS_PREFIX}/include" CACHE PATH "" FORCE)
set(ZSTD_LIBRARY "${DEPS_PREFIX}/lib/libzstd.a" CACHE FILEPATH "" FORCE)
set(MBEDTLS_INCLUDE_DIRS "${DEPS_PREFIX}/include" CACHE PATH "" FORCE)
set(MBEDTLS_LIBRARY "${DEPS_PREFIX}/lib/libmbedtls.a" CACHE FILEPATH "" FORCE)
set(MBEDX509_LIBRARY "${DEPS_PREFIX}/lib/libmbedx509.a" CACHE FILEPATH "" FORCE)
set(MBEDCRYPTO_LIBRARY "${DEPS_PREFIX}/lib/libmbedcrypto.a" CACHE FILEPATH "" FORCE)

# ---- libarchive (ZIP, TAR, GZ, BZ2, XZ, ZSTD, encrypted ZIP) ----
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_TEST OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(ENABLE_TAR OFF CACHE BOOL "" FORCE)
set(ENABLE_CPIO OFF CACHE BOOL "" FORCE)
set(ENABLE_CAT OFF CACHE BOOL "" FORCE)
set(ENABLE_UNZIP OFF CACHE BOOL "" FORCE)
set(ENABLE_ZLIB ON CACHE BOOL "" FORCE)
set(ENABLE_BZip2 ON CACHE BOOL "" FORCE)
set(ENABLE_LZMA ON CACHE BOOL "" FORCE)
set(ENABLE_ZSTD ON CACHE BOOL "" FORCE)
set(ENABLE_MBEDTLS ON CACHE BOOL "" FORCE)
set(ENABLE_OPENSSL OFF CACHE BOOL "" FORCE)
set(ENABLE_NETTLE OFF CACHE BOOL "" FORCE)
set(ENABLE_LZ4 OFF CACHE BOOL "" FORCE)
set(ENABLE_LZO OFF CACHE BOOL "" FORCE)
set(ENABLE_LIBB2 OFF CACHE BOOL "" FORCE)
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

# ---- PLzmaSDK (7z listing/extraction, including encrypted 7z) ----
set(LIBPLZMA_OPT_SHARED OFF CACHE BOOL "" FORCE)
set(LIBPLZMA_OPT_STATIC ON CACHE BOOL "" FORCE)
set(LIBPLZMA_OPT_TESTS OFF CACHE BOOL "" FORCE)
set(LIBPLZMA_OPT_ANDROID ON CACHE BOOL "" FORCE)
add_subdirectory(
    "${PLZMA_SOURCE_DIR}"
    "${CMAKE_CURRENT_BINARY_DIR}/plzmasdk"
    EXCLUDE_FROM_ALL)
if(NOT TARGET plzma_static)
    message(FATAL_ERROR "PLzmaSDK static target was not created")
endif()
set_target_properties(plzma_static PROPERTIES POSITION_INDEPENDENT_CODE ON)

# ---- UnRAR (RAR/RAR5, encrypted headers, solid archives) ----
set(UNRAR_SOURCES
    rar.cpp strlist.cpp strfn.cpp pathfn.cpp smallfn.cpp global.cpp
    file.cpp filefn.cpp filcreat.cpp archive.cpp arcread.cpp unicode.cpp
    system.cpp crypt.cpp crc.cpp rawread.cpp encname.cpp resource.cpp
    match.cpp timefn.cpp rdwrfn.cpp consio.cpp options.cpp errhnd.cpp
    rarvm.cpp secpassword.cpp rijndael.cpp getbits.cpp sha1.cpp sha256.cpp
    blake2s.cpp hash.cpp extinfo.cpp extract.cpp volume.cpp list.cpp find.cpp
    unpack.cpp headers.cpp threadpool.cpp rs16.cpp cmddata.cpp ui.cpp
    largepage.cpp filestr.cpp scantree.cpp dll.cpp qopen.cpp)
list(TRANSFORM UNRAR_SOURCES PREPEND "${UNRAR_SOURCE_DIR}/")
add_library(unrar STATIC ${UNRAR_SOURCES})
target_include_directories(unrar PUBLIC "${UNRAR_SOURCE_DIR}")
target_compile_definitions(unrar PRIVATE
    RARDLL=1 _FILE_OFFSET_BITS=64 _LARGEFILE_SOURCE=1)
target_compile_options(unrar PRIVATE -Os -fvisibility=hidden -w)
set_target_properties(unrar PROPERTIES
    CXX_STANDARD 11
    CXX_STANDARD_REQUIRED ON
    POSITION_INDEPENDENT_CODE ON)

# ---- JNI library ----
add_library(rarmob SHARED
    rarmob_jni.c
    rarmob_java.cpp
    rarmob_unrar.cpp
    rarmob_7z.cpp)

target_include_directories(rarmob PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${UNRAR_SOURCE_DIR}")
target_include_directories(rarmob SYSTEM PRIVATE
    "${PLZMA_SOURCE_DIR}"
    "${PLZMA_SOURCE_DIR}/src")

target_compile_definitions(rarmob PRIVATE
    _FILE_OFFSET_BITS=64
    HAVE_ANDROID_API_LEVEL_H=1
    LIBPLZMA_STATIC=1
    CMAKE_BUILD=1
    LIBPLZMA_BUILD=1)

target_compile_options(rarmob PRIVATE
    -Os
    -fvisibility=hidden
    -fstack-protector-strong
    -Wall
    -Wextra
    "$<$<COMPILE_LANGUAGE:C>:-Werror>"
    "$<$<COMPILE_LANGUAGE:CXX>:-fno-rtti>")

target_link_options(rarmob PRIVATE
    -Wl,--gc-sections
    -Wl,-z,relro
    -Wl,-z,now
    -Wl,--exclude-libs,ALL)

target_link_libraries(rarmob PRIVATE
    archive_static
    plzma_static
    unrar
    "${DEPS_PREFIX}/lib/libbz2.a"
    "${DEPS_PREFIX}/lib/liblzma.a"
    "${DEPS_PREFIX}/lib/libzstd.a"
    "${DEPS_PREFIX}/lib/libmbedcrypto.a"
    z
    log
    m)
