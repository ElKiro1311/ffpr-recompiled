"""Compile DXVK's built-in GLSL shaders to embedded SPIR-V headers (Vulkan 1.1)
and validate them.   shaders.py <prepared dxvk dir>

Uses glslangValidator and spirv-val from PATH or from the folder SHADER_TOOLS. Without glslangValidator it
uses glslc, which is the same compiler and comes with the NDK (shader-tools/<system>)."""
import os, pathlib, shutil, subprocess, sys
where = os.pathsep.join(filter(None, (os.environ.get("SHADER_TOOLS"), os.environ.get("PATH"))))
glslang, glslc, val = (shutil.which(t, path=where) for t in ("glslangValidator", "glslc", "spirv-val"))
if not val or not (glslang or glslc):
    sys.exit("shaders.py: glslangValidator (or glslc) and spirv-val are needed; see SHADER_TOOLS")
root = pathlib.Path(sys.argv[1]).resolve()
out = root / "generated"
out.mkdir(exist_ok=True)
n = 0
for d in ("src/dxvk/shaders", "src/dxvk/hud/shaders", "src/d3d11/shaders"):
    for sh in sorted((root / d).iterdir()):
        if sh.suffix not in (".comp", ".frag", ".vert", ".geom"):
            continue
        spv = out / (sh.stem + ".spv")
        header = out / (sh.stem + ".h")
        if glslang:
            subprocess.run([glslang, "--quiet", "--target-env", "vulkan1.1", str(sh), "-o", str(spv)], check=True)
            subprocess.run([glslang, "--quiet", "--target-env", "vulkan1.1", "--vn", sh.stem, str(sh), "-o", str(header)], check=True)
        else:
            subprocess.run([glslc, "--target-env=vulkan1.1", "-O0", str(sh), "-o", str(spv)], check=True)
            d = spv.read_bytes()
            words = ",".join("0x%08x" % int.from_bytes(d[i:i + 4], "little") for i in range(0, len(d), 4))
            header.write_text(f"#pragma once\nconst uint32_t {sh.stem}[] = {{\n{words}\n}};\n")
        subprocess.run([val, "--target-env", "vulkan1.1", str(spv)], check=True)
        n += 1
print(f"{n} built-in shaders generated and validated for Vulkan 1.1")
