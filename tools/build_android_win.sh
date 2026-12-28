#!/bin/sh
# Build libmain.so, with the runtime, the translator and DXVK, and libSDL3.so (arm64-v8a) on Windows with Git Bash and an installed NDK.
#   tools/build_android_win.sh [ninja target...]
# env: ANDROID_SDK, NDK_VERSION (default 29.0.14206865), BUILD (build folder), DXVK_SRC (DXVK with our changes), JIT_LIB (the translator, if it is
#      built already), JOBS (default 6), PYTHON
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd -W 2>/dev/null || pwd)
[ -f "$ROOT/tools/local.env" ] && . "$ROOT/tools/local.env"
NDK=$ANDROID_SDK/ndk/${NDK_VERSION:-29.0.14206865}
[ -f "$NDK/build/cmake/android.toolchain.cmake" ] || { echo "ANDROID_SDK ($ANDROID_SDK) has no NDK"; exit 1; }
BD=${BUILD:-$ROOT/build/android-lazy}
mkdir -p "$BD"
DXVK_SRC=${DXVK_SRC:-$ROOT/build/dxvk-src}
if [ "$(cat "$DXVK_SRC/PREPARE_SHA256" 2>/dev/null)" != "$(sha256sum "$ROOT/gfx/dxvk/prepare.py" | cut -d' ' -f1)" ] ||
   ! cmp -s "$ROOT/gfx/dxvk/hp_pipecache_header.h" "$DXVK_SRC/src/dxvk/hp_pipecache_header.h"; then
  "${PYTHON:-python}" "$ROOT/gfx/dxvk/prepare.py" "$ROOT/third_party/dxvk-native" "$DXVK_SRC"
  SHADER_TOOLS="$NDK/shader-tools/windows-x86_64" "${PYTHON:-python}" "$ROOT/gfx/dxvk/shaders.py" "$DXVK_SRC"
fi
if [ -z "$JIT_LIB" ]; then
  T=$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin
  export CARGO_TARGET_DIR=${CARGO_TARGET_DIR:-$ROOT/jit/target}
  # The messages of the Rust code name its source files: without the folders of this computer.
  flags=
  for p in "$(cygpath -w "${CARGO_HOME:-$HOME/.cargo}")=cargo" "$(cygpath -w "$CARGO_TARGET_DIR")=target" "$CARGO_TARGET_DIR=target" "$(cygpath -w "$ROOT")=."; do
    flags="$flags${flags:+$(printf '\037')}--remap-path-prefix=$p"
  done
  export CARGO_ENCODED_RUSTFLAGS="$flags"
  (cd "$ROOT/jit" && CC_aarch64_linux_android="$T/aarch64-linux-android29-clang.cmd" AR_aarch64_linux_android="$T/llvm-ar.exe" \
    nice -n 15 cargo build --release --target aarch64-linux-android -j${JOBS:-6})
  JIT_LIB=$CARGO_TARGET_DIR/aarch64-linux-android/release/libninahjit.a
fi
if [ ! -f "$BD/build.ninja" ] || [ "$ROOT/android/native/CMakeLists.txt" -nt "$BD/build.ninja" ]; then
  cmake -S "$ROOT/android/native" -B "$BD" -G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release \
    "-DDXVK_SOURCE=$DXVK_SRC" "-DNINAH_JIT_LIB=$JIT_LIB" \
    "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384" > "$BD.cmake.log" 2>&1 || { tail -30 "$BD.cmake.log"; exit 1; }
fi
nice -n 15 ninja -C "$BD" -j${JOBS:-6} ${*:-main SDL3-shared main_hook file_redirect_hook gsl_alloc_hook hook_impl}
J=$ROOT/android/app/src/main/jniLibs/arm64-v8a; mkdir -p "$J"
S="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
for l in libmain.so libSDL3.so libmain_hook.so libfile_redirect_hook.so libgsl_alloc_hook.so libhook_impl.so; do
  f=$(find "$BD" -name $l | head -1); [ -n "$f" ] && "$S" --strip-unneeded -o "$J/$l" "$f"
done
ls -l "$J"
