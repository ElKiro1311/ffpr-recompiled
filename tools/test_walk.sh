#!/bin/sh
# walk.c (runtime/src/walk.c), the bytes changed in a module when the game opens if W64_WALK is 60, 80 or 120:
# the invented module and table of tools/test_walk.c, built with the gcc of MSYS2. Exit 0 only if every case
# comes out right. Then tools/test_walk_steps.c runs the patched instructions of the game's own table on this
# CPU (no game needed), and tools/walk_margin_test.py checks the walk speeds. env: GCC, OUT (build folder)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd -W 2>/dev/null || pwd)
GCC=${GCC:-C:/msys64/ucrt64/bin/gcc}
OUT=${OUT:-$ROOT/build/test-walk}
[ -x "$GCC" ] || { echo "no gcc in $GCC"; exit 2; }
PATH="/c/msys64/ucrt64/bin:$PATH"
export PATH
mkdir -p "$OUT"
"$GCC" -O1 -g -Wall -Wextra -I"$ROOT/runtime/src" -I"$ROOT/runtime/include" \
    -o "$OUT/test_walk.exe" "$ROOT/tools/test_walk.c" "$ROOT/runtime/src/walk.c"
"$OUT/test_walk.exe"
"$GCC" -O1 -g -Wall -Wextra -I"$ROOT/runtime/src" -I"$ROOT/runtime/include" \
    -o "$OUT/test_walk_steps.exe" "$ROOT/tools/test_walk_steps.c" -lm
"$OUT/test_walk_steps.exe"
"$GCC" -O1 -g -Wall -Wextra -I"$ROOT/runtime/src" -I"$ROOT/runtime/include" \
    -o "$OUT/test_walk_later.exe" "$ROOT/tools/test_walk_later.c" -lm
"$OUT/test_walk_later.exe"
python "$ROOT/tools/walk_margin_test.py"
