#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERSIONS="$ROOT/native/versions.json"
THIRD_PARTY="$ROOT/native/third_party"
DEPS_ROOT="$ROOT/native/deps"
BUILD_ROOT="$ROOT/native/build-deps"
JOBS="${JOBS:-$(nproc)}"
ABIS=("${@:-arm64-v8a armeabi-v7a}")

if [ "${#ABIS[@]}" -eq 1 ] && [[ "${ABIS[0]}" == *" "* ]]; then
    # shellcheck disable=SC2206
    ABIS=(${ABIS[0]})
fi

version_of() {
    python3 - "$VERSIONS" "$1" <<'PY'
import json
import sys
with open(sys.argv[1], "r", encoding="utf-8") as handle:
    print(json.load(handle)[sys.argv[2]]["version"])
PY
}

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
    if [ -z "${ANDROID_NDK_ROOT:-}" ]; then
        ANDROID_NDK_HOME="$(find "$SDK_ROOT/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1)"
    else
        ANDROID_NDK_HOME="$ANDROID_NDK_ROOT"
    fi
fi
if [ -z "$ANDROID_NDK_HOME" ] || [ ! -f "$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" ]; then
    echo "Android NDK not found (set ANDROID_NDK_HOME)" >&2
    exit 1
fi

if ! command -v cmake >/dev/null 2>&1; then
    CMAKE_FROM_SDK="$(find "$SDK_ROOT/cmake" -type f -path '*/bin/cmake' 2>/dev/null | sort -V | tail -n 1)"
    if [ -n "$CMAKE_FROM_SDK" ]; then
        export PATH="$(dirname "$CMAKE_FROM_SDK"):$PATH"
    fi
fi
if ! command -v cmake >/dev/null 2>&1; then
    echo "cmake not found" >&2
    exit 1
fi

LIBARCHIVE_VERSION="$(version_of libarchive)"
UNRAR_VERSION="$(version_of unrar)"
PLZMA_VERSION="$(version_of plzmasdk)"
BZIP2_VERSION="$(version_of bzip2)"
XZ_VERSION="$(version_of xz)"
ZSTD_VERSION="$(version_of zstd)"
MBEDTLS_VERSION="$(version_of mbedtls)"

for dir in \
    "$THIRD_PARTY/libarchive-$LIBARCHIVE_VERSION" \
    "$THIRD_PARTY/unrar-$UNRAR_VERSION" \
    "$THIRD_PARTY/plzmasdk-$PLZMA_VERSION" \
    "$THIRD_PARTY/bzip2-$BZIP2_VERSION" \
    "$THIRD_PARTY/xz-$XZ_VERSION" \
    "$THIRD_PARTY/zstd-$ZSTD_VERSION" \
    "$THIRD_PARTY/mbedtls-$MBEDTLS_VERSION"; do
    if [ ! -d "$dir" ]; then
        echo "Missing native source $dir. Run scripts/fetch-native.sh first." >&2
        exit 1
    fi
done

TOOLCHAIN="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake"
LLVM_BIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"

run_cmake_build() {
    local name="$1"
    local source="$2"
    shift 2
    local build="$BUILD_ROOT/$ABI/$name"
    rm -rf "$build"
    cmake -S "$source" -B "$build" \
        -DCMAKE_TOOLCHAIN_FILE="$TOOLCHAIN" \
        -DANDROID_ABI="$ABI" \
        -DANDROID_PLATFORM=android-26 \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DCMAKE_INSTALL_LIBDIR=lib \
        -DCMAKE_INSTALL_INCLUDEDIR=include \
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        "$@"
    cmake --build "$build" --target install --parallel "$JOBS"
}

for ABI in "${ABIS[@]}"; do
    PREFIX="$DEPS_ROOT/$ABI"
    if [ -f "$PREFIX/.rarmob-ready" ]; then
        echo "Native dependencies for $ABI already built"
        continue
    fi
    rm -rf "$PREFIX"
    mkdir -p "$PREFIX/lib" "$PREFIX/include"

    echo "Building native dependencies for $ABI"

    run_cmake_build mbedtls "$THIRD_PARTY/mbedtls-$MBEDTLS_VERSION" \
        -DENABLE_PROGRAMS=OFF \
        -DENABLE_TESTING=OFF \
        -DUSE_SHARED_MBEDTLS_LIBRARY=OFF \
        -DUSE_STATIC_MBEDTLS_LIBRARY=ON \
        -DMBEDTLS_FATAL_WARNINGS=OFF

    run_cmake_build xz "$THIRD_PARTY/xz-$XZ_VERSION" \
        -DBUILD_SHARED_LIBS=OFF \
        -DXZ_TOOL_XZ=OFF \
        -DXZ_TOOL_XZDEC=OFF \
        -DXZ_TOOL_LZMADEC=OFF \
        -DXZ_TOOL_LZMAINFO=OFF \
        -DXZ_TOOL_SCRIPTS=OFF \
        -DXZ_TOOL_SYMLINKS=OFF \
        -DXZ_NLS=OFF \
        -DXZ_DOC=OFF \
        -DXZ_DOXYGEN=OFF

    run_cmake_build zstd "$THIRD_PARTY/zstd-$ZSTD_VERSION/build/cmake" \
        -DZSTD_BUILD_PROGRAMS=OFF \
        -DZSTD_BUILD_TESTS=OFF \
        -DZSTD_BUILD_CONTRIB=OFF \
        -DZSTD_BUILD_SHARED=OFF \
        -DZSTD_BUILD_STATIC=ON \
        -DZSTD_LEGACY_SUPPORT=OFF \
        -DZSTD_MULTITHREAD_SUPPORT=OFF

    BZIP2_SRC="$THIRD_PARTY/bzip2-$BZIP2_VERSION"
    BZIP2_BUILD="$BUILD_ROOT/$ABI/bzip2"
    rm -rf "$BZIP2_BUILD"
    mkdir -p "$BZIP2_BUILD"
    case "$ABI" in
        arm64-v8a) TRIPLE="aarch64-linux-android26" ;;
        armeabi-v7a) TRIPLE="armv7a-linux-androideabi26" ;;
        x86_64) TRIPLE="x86_64-linux-android26" ;;
        *) echo "Unsupported ABI: $ABI" >&2; exit 1 ;;
    esac
    CC="$LLVM_BIN/${TRIPLE}-clang"
    AR="$LLVM_BIN/llvm-ar"
    for file in blocksort huffman crctable randtable compress decompress bzlib; do
        "$CC" -O2 -fPIC -D_FILE_OFFSET_BITS=64 -I"$BZIP2_SRC" \
            -c "$BZIP2_SRC/$file.c" -o "$BZIP2_BUILD/$file.o"
    done
    "$AR" rcs "$PREFIX/lib/libbz2.a" "$BZIP2_BUILD"/*.o
    cp "$BZIP2_SRC/bzlib.h" "$PREFIX/include/bzlib.h"

    touch "$PREFIX/.rarmob-ready"
    echo "Native dependencies ready for $ABI at $PREFIX"
done
