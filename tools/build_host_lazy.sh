#!/bin/sh
# Linux x86-64 debug host in Lazy JIT mode (no generated game code): runtime + JIT + D3D11 bridge + DXVK.
#   tools/build_host_lazy.sh   -> build/host-lazy/ffprhost      env: JOBS
# Run inside the build image (docker/Dockerfile, ANDROID=0).
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd); cd "$ROOT"
J=${JOBS:-16}
(cd jit && CARGO_TARGET_DIR="$ROOT/build/jit-host" cargo build --release -j "$J" 2>&1 | tail -3)
sh tools/build_dxvk.sh host | tail -2
B=build/host-lazy; mkdir -p $B
D=build/dxvk-src
RT="-O1 -g -Wall -Wno-unused-function -Wno-unused-variable -fwrapv -fno-strict-aliasing -ffp-contract=off -mcx16 -DW64_LAZY_JIT=1 -DW64_TOUR -Iruntime/include -Iruntime/src"
DX="-DDXVK_NATIVE -DDXVK_PLATFORM_LINUX -DNOMINMAX -I$D -I$D/include -I$D/src/util -I$D/include/native -I$D/include/native/windows -I$D/include/native/directx -I$D/generated"
new=0; for h in runtime/src/*.h runtime/include/*.h gfx/*.h; do [ "$h" -nt $B/.stamp ] && new=1; done
[ -f $B/.stamp ] || new=1
{ for f in runtime/src/*.c runtime/include/eh64.c host/main.c; do
    o=$B/$(basename $f .c).o
    if [ $new = 1 ] || [ ! -f $o ] || [ $f -nt $o ]; then echo "clang $RT -c $f -o $o"; fi
  done
  for f in gfx/hp_d3d11.cpp gfx/bc.cpp; do
    o=$B/$(basename $f .cpp).o
    if [ $new = 1 ] || [ ! -f $o ] || [ $f -nt $o ]; then echo "clang++ -std=c++17 -O1 -g -w $DX -c $f -o $o"; fi
  done; } > $B/todo.txt
xargs -P "$J" -I{} sh -c '{}' < $B/todo.txt
touch $B/.stamp
clang++ -rdynamic -o $B/ffprhost $B/*.o build/dxvk-host/libhp_dxvk.a build/jit-host/release/libninahjit.a -lvulkan -lX11 -lpthread -ldl -lm
ls -la $B/ffprhost
