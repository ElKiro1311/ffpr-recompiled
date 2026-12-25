# Third-party notices

This repository holds the code of the app, its runtime and its translator, under the MIT licence (`LICENSE`). It starts from
[No, I'm not a Human for Android](https://github.com/zwaetschge/no-im-not-a-human-android), © 2026 zwaetschge, MIT. The files of `runtime/include/` (the state of the
processor and C++ exceptions) come from [pcrecomp](https://github.com/sp00nznet/pcrecomp), © 2026 sp00nz, MIT.

`android/app/src/main/java/com/recomplauncher/savedoor/RecompSaveDoor.java` is RecompLauncher's save door, copied unchanged
from [RecompLauncher](https://github.com/elripalda/RecompLauncher) by elripalda. It is under the GNU GPL 3.0 (the `LICENSE` next to
it). Because the app includes it, the APK as a whole is distributed under the GPL 3.0; the rest of the code keeps the MIT licence,
which the GPL 3.0 allows, and the whole source is in this repository.

The build downloads these projects and links them into the app. Their full licences are in the app ("About and licences") and
in `android/app/src/main/assets/licenses.txt`, which `tools/licenses.py` writes.

| Project | Licence | What for |
|---|---|---|
| [DXVK Native](https://github.com/Joshua-Ashton/dxvk-native) 1.9.2b, from [DXVK](https://github.com/doitsujin/dxvk) | zlib | Direct3D 11 on top of Vulkan |
| [SDL](https://github.com/libsdl-org/SDL) 3.2.12 | zlib | Window, touch, gamepads and sound on Android |
| [Cranelift](https://github.com/bytecodealliance/wasmtime) 0.138 | Apache 2.0 with LLVM exception | Generates the ARM64 code |
| [iced-x86](https://github.com/icedland/iced) 1.22 | MIT | Reads the x86-64 code |
| [libadrenotools](https://github.com/bylaws/libadrenotools) and linkernsbypass | BSD 2-clause | Vulkan drivers that the user imports |
| Small Rust libraries that Cranelift needs | MIT, Apache 2.0, zlib | |
| BCn CPU decompression (`gfx/bc.cpp`, `gfx/bc.h`, `gfx/bc7tables.h`) | MIT (this project's licence) | Own implementation from the BC1-BC7 block layouts; no third-party code. `tools/test_bc.py` compares it against Pillow's BCn decoder |

*FINAL FANTASY* is a trademark of Square Enix, Unity of Unity Technologies, and Steam of Valve. This project has nothing to do
with them. It contains nothing of the games: everybody uses their own copy.
