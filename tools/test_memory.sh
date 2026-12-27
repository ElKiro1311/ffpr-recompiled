#!/bin/sh
# Test the REAL VirtualFree_ (runtime/src/k32_sync.c) and w64_thread_attach/w64_thread_detach
# (runtime/src/core.c) without a phone or Linux-only syscalls.
# env: GCC, OUT
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd -W 2>/dev/null || pwd)
GCC=${GCC:-C:/msys64/ucrt64/bin/gcc}
if [ ! -x "$GCC" ]; then
  GCC=$(command -v gcc || command -v clang || true)
fi
[ -n "$GCC" ] || { echo "no gcc/clang found"; exit 2; }
OUT=${OUT:-$ROOT/build/test-memory}
PATH="/c/msys64/ucrt64/bin:$PATH"
export PATH
mkdir -p "$OUT"

cat > "$OUT/extract.py" << 'EOF'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
out = pathlib.Path(sys.argv[2])

k32 = (root / "runtime/src/k32_sync.c").read_text(encoding="utf-8")
start = k32.index("static void VirtualFree_(CPU *c)")
end = k32.index("\n/* All guest memory stays readable", start)
(out / "extracted_virtualfree.inc").write_text(k32[start:end] + "\n", encoding="utf-8")

core = (root / "runtime/src/core.c").read_text(encoding="utf-8")
s1 = core.index("void w64_thread_attach(CPU *c)")
e1 = core.index("\nCPU *w64_cpu(void)", s1)
s2 = core.index("void w64_thread_detach(void)")
e2 = core.index("\nuint64_t w64_thread_id(void)", s2)
(out / "extracted_thread_stack.inc").write_text(core[s1:e1] + "\n" + core[s2:e2] + "\n", encoding="utf-8")
EOF
python "$OUT/extract.py" "$ROOT" "$OUT"

"$GCC" -O1 -g -Wall -Wextra -I"$OUT" \
    -o "$OUT/test_memory" "$ROOT/tools/test_memory.c" -pthread
"$OUT/test_memory"
