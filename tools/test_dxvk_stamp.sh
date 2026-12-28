#!/bin/sh
# When is the prepared DXVK source stale? Runs tools/build_android_win.sh, tools/build_dxvk.sh and the check that
# gfx/dxvk/CMakeLists.txt includes on a pretend prepared copy: no phone, NDK or DXVK checkout.
# The programs the two scripts call (python3, cmake, ninja, git) are stand-ins that only write down their arguments.
# env: PYTHON, CMAKE
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
PY=${PYTHON:-$(command -v python || command -v python3)}
CMAKE=${CMAKE:-$(command -v cmake)}
[ -n "$PY" ] || { echo "no python found"; exit 2; }
[ -n "$CMAKE" ] || { echo "no cmake found"; exit 2; }
mkdir -p "$ROOT/build"
TMP_DIR=$(mktemp -d "$ROOT/build/test-dxvk-stamp.XXXXXX") || exit 2
trap 'rm -rf "$TMP_DIR"' EXIT
W=$(cd "$TMP_DIR" && { pwd -W 2>/dev/null || pwd; })
P="$W/a tree/port"    # with a space, like some user folders

mkdir -p "$W/bin" "$W/sdk/ndk/29.0.14206865/build/cmake"
: > "$W/sdk/ndk/29.0.14206865/build/cmake/android.toolchain.cmake"
for t in python3 cmake ninja git; do
  printf '#!/bin/sh\necho "%s $*" >> "$STAMP_LOG"\n' "$t" > "$W/bin/$t"
  chmod +x "$W/bin/$t"
done
# What prepare.py leaves behind for the three checks: its own line that writes PREPARE_SHA256, and the header.
cat > "$W/prepared.py" << 'EOF'
import hashlib, pathlib, shutil, sys, types
script, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
lines = [l for l in script.read_text(encoding="utf-8").splitlines() if '"PREPARE_SHA256"' in l]
if len(lines) != 1:
    raise SystemExit("prepare.py: expected one line that writes PREPARE_SHA256")
(out / "src/dxvk").mkdir(parents=True)
shutil.copy2(script.parent / "hp_pipecache_header.h", out / "src/dxvk/hp_pipecache_header.h")
exec(lines[0], {"args": types.SimpleNamespace(output=out), "here": script.parent, "__file__": str(script),
                "hashlib": hashlib, "pathlib": pathlib})
EOF

failed=0
ok() { echo "  ok    $1"; }
fail() { echo "  FAIL  $1"; sed 's/^/  | /' "$W/out" "$W/log"; failed=1; }

# a new pretend tree with an up to date prepared copy
fresh() {
  rm -rf "$W/a tree" "$W/bd"
  mkdir -p "$P/tools" "$P/gfx/dxvk" "$P/build" "$W/bd"
  cp "$ROOT/tools/build_android_win.sh" "$ROOT/tools/build_dxvk.sh" "$P/tools/"
  cp "$ROOT/gfx/dxvk/prepare.py" "$ROOT/gfx/dxvk/hp_pipecache_header.h" "$ROOT/gfx/dxvk/check_source.cmake" "$P/gfx/dxvk/"
  "$PY" "$W/prepared.py" "$P/gfx/dxvk/prepare.py" "$P/build/dxvk-src" || exit 2
}

# run <script>: with the stand-ins; $W/log gets what the script called, $W/out what it printed
run() {
  : > "$W/log"
  (
    unset DXVK_SRC NDK_VERSION
    PATH="$(cd "$W/bin" && pwd):$PATH"
    export PATH STAMP_LOG="$W/log" GIT_CONFIG_GLOBAL="$W/gitconfig" PYTHON="$W/bin/python3" \
      ANDROID_SDK="$W/sdk" BUILD="$W/bd" JIT_LIB=none
    sh "$P/tools/$1"
  ) > "$W/out" 2>&1
}

# expect <up to date|stale>: what the two scripts and the CMake check do with the tree as it is now
expect() {
  if [ "$1" = stale ]; then times=1; else times=0; fi
  for script in build_android_win.sh build_dxvk.sh; do
    run $script; code=$?
    prepared=$(grep -c '^python3 .*/prepare\.py ' "$W/log")
    shaders=$(grep -c '^python3 .*/shaders\.py \|^python3 gfx/dxvk/shaders\.py ' "$W/log")
    built=$(grep -c '^ninja ' "$W/log")
    if [ "$code $built $prepared $shaders" = "0 1 $times $times" ]; then ok "$script: $1"
    else fail "$script: wanted $1; exit $code, built $built, prepare.py $prepared, shaders.py $shaders"; fi
  done
  : > "$W/log"
  "$CMAKE" "-DDXVK_SOURCE=$P/build/dxvk-src" -P "$P/gfx/dxvk/check_source.cmake" > "$W/out" 2>&1; code=$?
  said=$(grep -c 'DXVK source is stale' "$W/out")
  if [ "$1" = stale ]; then [ $code != 0 ] && [ "$said" = 1 ]; else [ $code = 0 ] && [ "$said" = 0 ]; fi
  if [ $? = 0 ]; then ok "CMake check: $1"; else fail "CMake check: wanted $1; exit $code"; fi
}

echo "== all up to date"
fresh
expect "up to date"

echo "== prepare.py changed"
fresh
echo "# changed" >> "$P/gfx/dxvk/prepare.py"
expect stale

echo "== header changed"
fresh
echo "// changed" >> "$P/gfx/dxvk/hp_pipecache_header.h"
expect stale

echo "== header missing in the prepared copy"
fresh
rm "$P/build/dxvk-src/src/dxvk/hp_pipecache_header.h"
expect stale

echo "== CMakeLists.txt uses that check"
: > "$W/out"; : > "$W/log"
if grep -qxF 'include("${CMAKE_CURRENT_LIST_DIR}/check_source.cmake")' "$ROOT/gfx/dxvk/CMakeLists.txt"; then
  ok "it includes check_source.cmake"
else
  fail "gfx/dxvk/CMakeLists.txt does not include check_source.cmake"
fi

[ $failed = 0 ] && echo "DXVK stamp: all cases pass"
exit $failed
