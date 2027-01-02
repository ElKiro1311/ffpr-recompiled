#!/bin/sh
# widefont.c (runtime/src/widefont.c), the wide Japanese font option: which font bundle
# paths are redirected with the option on and off, and the jump-table entries changed
# in a made-up module (invented and the six games' own tables). No device, no javac and
# no JAVA_HOME: it only needs a C compiler, taken from PATH (gcc or cc), or the MSYS2
# gcc if that is where this machine keeps it. Exit 0 only if every case comes out right.
# env: CC, OUT (build folder)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd -W 2>/dev/null || pwd)
OUT=${OUT:-$ROOT/build/test-wide-font}
CC=${CC:-}
if [ -z "$CC" ]; then
    if command -v gcc >/dev/null 2>&1; then
        CC=gcc
    elif command -v cc >/dev/null 2>&1; then
        CC=cc
    elif [ -x /c/msys64/ucrt64/bin/gcc ]; then
        CC=/c/msys64/ucrt64/bin/gcc
        PATH="/c/msys64/ucrt64/bin:$PATH"
        export PATH
    else
        echo "no C compiler in PATH (gcc or cc) and no MSYS2 gcc"
        exit 2
    fi
fi
mkdir -p "$OUT"
"$CC" -O1 -g -Wall -Wextra -I"$ROOT/runtime/src" -I"$ROOT/runtime/include" \
    -o "$OUT/test_wide_font.exe" "$ROOT/tools/test_wide_font.c"
"$OUT/test_wide_font.exe"
