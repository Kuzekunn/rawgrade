#!/bin/bash
# Builds static libjxl (decoder) for host + Android ABIs. Output: third_party/jxl-out/<abi>/
set -e
cd "$(dirname "$0")"
# Fetches libjxl v0.11.1 (with submodules) on first run.
# Env: ANDROID_SDK_ROOT (default $HOME/Android/Sdk), NDK_VERSION, CMAKE_VERSION.
SRC=$PWD/libjxl
[ -d "$SRC" ] || git clone --depth 1 --branch v0.11.1 --recurse-submodules --shallow-submodules \
  https://github.com/libjxl/libjxl.git "$SRC"
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}
NDK=$SDK/ndk/${NDK_VERSION:-27.2.12479018}
CMAKE=$SDK/cmake/${CMAKE_VERSION:-3.22.1}/bin/cmake
COMMON="-DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DBUILD_TESTING=OFF
 -DJPEGXL_ENABLE_TOOLS=OFF -DJPEGXL_ENABLE_JNI=OFF -DJPEGXL_ENABLE_DEVTOOLS=OFF
 -DJPEGXL_ENABLE_BENCHMARK=OFF -DJPEGXL_ENABLE_EXAMPLES=OFF -DJPEGXL_ENABLE_MANPAGES=OFF
 -DJPEGXL_ENABLE_SJPEG=OFF -DJPEGXL_ENABLE_OPENEXR=OFF -DJPEGXL_ENABLE_JPEGLI=OFF
 -DJPEGXL_ENABLE_TRANSCODE_JPEG=OFF -DJPEGXL_ENABLE_DOXYGEN=OFF -DJPEGXL_ENABLE_PLUGINS=OFF
 -DJPEGXL_ENABLE_SKCMS=ON -DJPEGXL_FORCE_SYSTEM_BROTLI=OFF -DJPEGXL_FORCE_SYSTEM_HWY=OFF
 -DJPEGXL_ENABLE_FUZZERS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON"
build() { # abi extra...
  local abi=$1; shift
  local B=$PWD/jxl-build/$abi O=$PWD/jxl-out/$abi
  $CMAKE -S $SRC -B $B -G Ninja -DCMAKE_MAKE_PROGRAM=$(dirname $CMAKE)/ninja $COMMON -DCMAKE_INSTALL_PREFIX=$O "$@" > $B.log 2>&1 \
   && $CMAKE --build $B -j6 >> $B.log 2>&1 && $CMAKE --install $B >> $B.log 2>&1 && echo "$abi OK" || echo "$abi FAIL (see $B.log)"
}
mkdir -p jxl-build
build host &
build arm64-v8a -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=29 -DANDROID_STL=c++_static -DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 &
build x86_64 -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake -DANDROID_ABI=x86_64 -DANDROID_PLATFORM=29 -DANDROID_STL=c++_static &
wait
ls jxl-out/*/lib/
