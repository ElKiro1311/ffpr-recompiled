#!/bin/sh
# Fetch the pinned third-party sources used by the build into third_party/ (never committed):
#   - dxvk-native (zlib, Direct3D 11 -> Vulkan) at tag native-1.9.2b
#   - SDL 3.2.12 (zlib, Android window/input/gamepad/audio)
#   - libadrenotools (BSD-2-Clause, loads a Vulkan driver that the user imports)
#   - two headers of Vulkan 1.2.182 (Apache-2.0) that dxvk-native does not carry
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
TP=$ROOT/third_party

DXVK_REPO=https://github.com/Joshua-Ashton/dxvk-native.git
DXVK_TAG=native-1.9.2b

mkdir -p "$TP/dl"
cd "$TP"
get() { [ -s "$2" ] || curl -fsSL -o "$2" "$1"; }

if [ ! -d dxvk-native/.git ]; then
  git clone -q --depth 1 --branch "$DXVK_TAG" "$DXVK_REPO" dxvk-native
  echo "dxvk-native $DXVK_TAG"
fi

[ -d SDL3-3.2.12 ] || {
  get https://github.com/libsdl-org/SDL/releases/download/release-3.2.12/SDL3-3.2.12.tar.gz dl/SDL3-3.2.12.tar.gz
  tar xzf dl/SDL3-3.2.12.tar.gz
}

if [ ! -f libadrenotools/CMakeLists.txt ]; then
  git clone -q --depth 1 --recursive https://github.com/bylaws/libadrenotools.git libadrenotools
  echo "libadrenotools ready"
fi

for h in vulkan_android.h vulkan_xlib.h; do
  mkdir -p dxvk_android_include
  get https://raw.githubusercontent.com/KhronosGroup/Vulkan-Headers/v1.2.182/include/vulkan/$h dxvk_android_include/$h
done

echo "third_party ready"
