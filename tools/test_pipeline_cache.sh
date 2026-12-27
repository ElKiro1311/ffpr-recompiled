#!/bin/sh
# Test port/gfx/dxvk/hp_pipecache_header.h directly (the exact header copied into DXVK by prepare.py).
# env: GXX, OUT
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd -W 2>/dev/null || pwd)
GXX=${GXX:-C:/msys64/ucrt64/bin/g++}
if [ ! -x "$GXX" ]; then
  GXX=$(command -v g++ || command -v clang++ || true)
fi
[ -n "$GXX" ] || { echo "no g++/clang++ found"; exit 2; }
OUT=${OUT:-$ROOT/build/test-pipeline-cache}
PATH="/c/msys64/ucrt64/bin:$PATH"
export PATH
mkdir -p "$OUT"
"$GXX" -std=c++17 -O1 -g -Wall -Wextra -I"$ROOT/gfx/dxvk" \
    -o "$OUT/test_pipeline_cache" "$ROOT/tools/test_pipeline_cache.cpp"
"$OUT/test_pipeline_cache"
