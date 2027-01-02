#!/bin/sh
# What the app is told when a game cannot make its Direct3D device (runtime/src/failure.c, gfx/dxvk/hp_why.h), with the Linux
# program (tools/build_host_lazy.sh) and the software GPU of Mesa. Inside the build image:
#   tools/test_failure.sh <game dir> [work dir]
# Six cases, each with a new user folder <work dir>/aviso-<case>:
#   works               nothing is taken away: the game shows its first image and leaves no file of a failure
#   features            two still-required features are taken away: the file names those two and nothing else
#   extension           a required extension is taken away: the file names it
#   nogpu               no graphics chip at all: the file says so
#   powervr             textureCompressionBC and fillModeNonSolid are taken away (a PowerVR GPU):
#                       DXVK no longer requires either, so the game opens like "works"
#   no-geometry-shader  geometryShader is taken away (e.g. PowerVR GE8300):
#                       DXVK no longer requires it, so the game opens like "works"
# Exit 0 only if the six come out right. env: BIN (the program), LIMIT (seconds for each case, default 300)
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
GAME=${1:?usage: tools/test_failure.sh <game dir> [work dir]}
OUT=${2:-$ROOT/build/test-failure}
BIN=${BIN:-$ROOT/build/host-lazy/ffprhost}
[ -x "$BIN" ] || { echo "no $BIN: run tools/build_host_lazy.sh first"; exit 2; }
[ -d "$GAME" ] || { echo "no game in $GAME"; exit 2; }
mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)
if [ -z "${DISPLAY:-}" ]; then
  Xvfb :99 -screen 0 1280x720x24 >/dev/null 2>&1 &
  trap "kill $! 2>/dev/null" EXIT
  export DISPLAY=:99
  sleep 1
fi
failed=0

# start <case> [VAR=value...]: the game in the background; sets u (its user folder), log and pid
start() {
  u=$OUT/aviso-$1; log=$OUT/aviso-$1.log; shift
  rm -rf "$u" "$log"; mkdir -p "$u"
  env "$@" W64_TIMEOUT="${LIMIT:-300}" W64_SCREEN=640x360 W64_ASSETS="$ROOT/android/app/src/main/assets" \
    DXVK_STATE_CACHE_PATH="$u" DXVK_LOG_PATH="$u" "$BIN" "$GAME" "$u" >"$log" 2>&1 &
  pid=$!
}
# the values of one name in the file of the failure, in one line
values() { sed -n "s/^$1=//p" "$u/failure.txt" 2>/dev/null | sort | tr '\n' ' ' | sed 's/ $//'; }
# is <what> <got> <wanted>
is() {
  if [ "$2" = "$3" ]; then echo "  ok    $1: '$2'"; else echo "  FAIL  $1: '$2', wanted '$3'"; ok=0; fi
}
show() {
  echo "  --- log"
  grep -a -E '^\[(failure|d3d11|dxgi|msgbox|host)\]|HP_DXVK_LACKS|^err:' "$log" | head -${1:-30} | sed 's/^/  | /'
  if [ -f "$u/failure.txt" ]; then echo "  --- failure.txt"; sed 's/^/  | /' "$u/failure.txt"; fi
}
result() {
  if [ $ok = 1 ]; then echo "PASS $1"; else echo "FAIL $1"; failed=1; tail -15 "$log" | sed 's/^/  > /'; fi
}

echo "== works"
ok=1
start works
while kill -0 $pid 2>/dev/null && ! grep -a -q '^\[failure\] first image' "$log"; do sleep 1; done
sleep 5
is "still running after its first image" "$(kill -0 $pid 2>/dev/null && echo yes || echo no)" yes
kill $pid 2>/dev/null; wait $pid 2>/dev/null
is "first image" "$(grep -a -c '^\[failure\] first image' "$log")" 1
is "file of a failure" "$(ls "$u" | grep -c '^failure')" 0
is "reasons in the log" "$(grep -a -c '^\[failure\] [a-z]*=' "$log")" 0
show 8; result works

# the three failures: the game ends by itself and leaves the file
refused() {
  wait $pid; code=$?
  show
  is "it ended before the limit" "$(grep -a -c '^\[host\] timeout' "$log")" 0
  is "no image" "$(grep -a -c '^\[failure\] first image' "$log")" 0
  is kind "$(values kind)" gpu
}

echo "== features"
ok=1
start features HP_DXVK_LACKS=depthBiasClamp,depthClamp
refused
is features "$(values feature)" "depthBiasClamp depthClamp"
is extensions "$(values extension)" ""
is "graphics chip named" "$([ -n "$(values gpu)" ] && echo yes || echo no)" yes
is "driver named" "$([ -n "$(values driver)" ] && echo yes || echo no)" yes
is "Vulkan version" "$(values vulkan | grep -c '^1\.[0-9]*\.[0-9]*$')" 1
result features

echo "== extension"
ok=1
start extension HP_DXVK_LACKS=VK_KHR_swapchain
refused
is features "$(values feature)" ""
is extensions "$(values extension)" VK_KHR_swapchain
result extension

echo "== powervr"
ok=1
start powervr HP_DXVK_LACKS=textureCompressionBC,fillModeNonSolid
while kill -0 $pid 2>/dev/null && ! grep -a -q '^\[failure\] first image' "$log"; do sleep 1; done
sleep 5
is "still running after its first image" "$(kill -0 $pid 2>/dev/null && echo yes || echo no)" yes
kill $pid 2>/dev/null; wait $pid 2>/dev/null
is "first image" "$(grep -a -c '^\[failure\] first image' "$log")" 1
is "file of a failure" "$(ls "$u" | grep -c '^failure')" 0
is "reasons in the log" "$(grep -a -c '^\[failure\] [a-z]*=' "$log")" 0
show 8; result powervr

echo "== no-geometry-shader"
ok=1
start no-geometry-shader HP_DXVK_LACKS=geometryShader
while kill -0 $pid 2>/dev/null && ! grep -a -q '^\[failure\] first image' "$log"; do sleep 1; done
sleep 5
is "still running after its first image" "$(kill -0 $pid 2>/dev/null && echo yes || echo no)" yes
kill $pid 2>/dev/null; wait $pid 2>/dev/null
is "first image" "$(grep -a -c '^\[failure\] first image' "$log")" 1
is "file of a failure" "$(ls "$u" | grep -c '^failure')" 0
is "reasons in the log" "$(grep -a -c '^\[failure\] [a-z]*=' "$log")" 0
show 8; result no-geometry-shader

echo "== nogpu"
ok=1
start nogpu DXVK_FILTER_DEVICE_NAME=no-such-graphics-chip
refused
is nogpu "$(values nogpu)" 1
is features "$(values feature)" ""
is extensions "$(values extension)" ""
result nogpu

[ $failed = 0 ] && echo "the six cases pass"
exit $failed
