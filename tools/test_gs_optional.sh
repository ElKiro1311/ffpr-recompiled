#!/bin/sh
# Test without device or game that geometryShader is optional in prepare.py and test_failure.sh.
# Usage: sh port/tools/test_gs_optional.sh
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
PY=""
for cand in python python3 py; do
  if command -v "$cand" >/dev/null 2>&1 && "$cand" --version >/dev/null 2>&1; then
    PY="$cand"
    break
  fi
done
[ -n "$PY" ] || { echo "FAIL: working python not found in PATH"; exit 2; }

TMP=$(mktemp -d "${TMPDIR:-/tmp}/test_gs_optional.XXXXXX")
trap 'rm -rf "$TMP"' EXIT

cat <<'PYEOF' > "$TMP/check.py"
import os
import pathlib
import py_compile
import re
import sys

root = pathlib.Path(sys.argv[1])
prepare_py = root / "gfx" / "dxvk" / "prepare.py"
test_failure_sh = root / "tools" / "test_failure.sh"

# 1. prepare.py must be valid Python
py_compile.compile(str(prepare_py), doraise=True)
prep = prepare_py.read_text(encoding="utf-8")

# 2. Check the exact patch rules present in prepare.py
def fail(msg):
    print(f"FAIL: {msg}")
    sys.exit(1)

if re.search(r'enabled\.core\.features\.geometryShader\s*=\s*supported\.core\.features\.geometryShader;', prep) is None:
    fail("prepare.py does not set geometryShader from supported.core.features.geometryShader")

if 'GPU lacks geometryShader; starting without it' not in prep:
    fail("prepare.py does not log when GPU lacks geometryShader")

if 'CreateGeometryShader called without geometryShader feature; returning E_NOTIMPL' not in prep:
    fail("prepare.py does not guard and log CreateGeometryShader when geometryShader is missing")

if 'CreateGeometryShaderWithStreamOutput called without geometryShader feature; returning E_NOTIMPL' not in prep:
    fail("prepare.py does not guard and log CreateGeometryShaderWithStreamOutput when geometryShader is missing")

if 'if (m_hasGeometryShader)' not in prep:
    fail("prepare.py does not guard meta fallback geometry shader creation")

if 'if (m_shaderGeom && m_hasGeometryShader) {' not in prep:
    fail("prepare.py does not guard VK_SHADER_STAGE_GEOMETRY_BIT pipeline stage creation")

for meta in ("src/dxvk/dxvk_meta_blit.cpp", "src/dxvk/dxvk_meta_copy.cpp", "src/dxvk/dxvk_meta_resolve.cpp"):
    if meta not in prep:
        fail(f"prepare.py does not patch {meta}")

# hpLack() must still be generated from checkFeatureSupport terms so HP_DXVK_LACKS=geometryShader
# zeroes m_deviceFeatures.core.features.geometryShader before GetDeviceFeatures reads it.
if 'lack(m_deviceFeatures.%s, "%s");' not in prep:
    fail("prepare.py lost hpLack() generation for HP_DXVK_LACKS")

if 'need(m_deviceFeatures.%s, required.%s, "%s");' not in prep:
    fail("prepare.py lost hpMissingFeatures() generation")

# 3. Extract the geometryShader replace(...) calls and apply them to a minimal DXVK sample
sample = {
    "src/d3d11/d3d11_device.cpp": (
        "  HRESULT STDMETHODCALLTYPE D3D11Device::CreateGeometryShader(\n"
        "    const void* pShaderBytecode, SIZE_T BytecodeLength,\n"
        "    ID3D11ClassLinkage* pClassLinkage, ID3D11GeometryShader** ppGeometryShader) {\n"
        "    InitReturnPtr(ppGeometryShader);\n"
        "    D3D11CommonShader module;\n"
        "    \n"
        "    DxbcModuleInfo moduleInfo;\n"
        "    return S_OK;\n"
        "  }\n\n"
        "  HRESULT STDMETHODCALLTYPE D3D11Device::CreateGeometryShaderWithStreamOutput(\n"
        "    const void* pShaderBytecode, SIZE_T BytecodeLength,\n"
        "    const D3D11_SO_DECLARATION_ENTRY* pSODeclaration, UINT NumEntries,\n"
        "    const UINT* pBufferStrides, UINT NumStrides, UINT RasterizedStream,\n"
        "    ID3D11ClassLinkage* pClassLinkage, ID3D11GeometryShader** ppGeometryShader) {\n"
        "    InitReturnPtr(ppGeometryShader);\n"
        "    D3D11CommonShader module;\n\n"
        "    if (!m_dxvkDevice->features().extTransformFeedback.transformFeedback)\n"
        "      return DXGI_ERROR_INVALID_CALL;\n"
        "    return S_OK;\n"
        "  }\n\n"
        "  DxvkDeviceFeatures D3D11Device::GetDeviceFeatures(\n"
        "    const Rc<DxvkAdapter>& adapter, D3D_FEATURE_LEVEL featureLevel) {\n"
        "    DxvkDeviceFeatures supported = adapter->features();\n"
        "    DxvkDeviceFeatures enabled   = {};\n\n"
        "    enabled.core.features.geometryShader                          = VK_TRUE;\n"
        "    return enabled;\n"
        "  }\n"
    ),
    "src/dxvk/dxvk_meta_blit.h": "    VkShaderModule m_shaderGeom   = VK_NULL_HANDLE;\n",
    "src/dxvk/dxvk_meta_blit.cpp": (
        "    } else {\n"
        "      m_shaderVert = createShaderModule(dxvk_fullscreen_vert);\n"
        "      m_shaderGeom = createShaderModule(dxvk_fullscreen_geom);\n"
        "    }\n"
        "    if (m_shaderGeom) {\n"
        "      gsStage.stage = VK_SHADER_STAGE_GEOMETRY_BIT;\n"
        "    }\n"
    ),
    "src/dxvk/dxvk_meta_copy.h": "    VkShaderModule m_shaderGeom = VK_NULL_HANDLE;\n",
    "src/dxvk/dxvk_meta_copy.cpp": (
        "    } else {\n"
        "      m_shaderVert = createShaderModule(dxvk_fullscreen_vert);\n"
        "      m_shaderGeom = createShaderModule(dxvk_fullscreen_geom);\n"
        "    }\n"
        "    if (m_shaderGeom) {\n"
        "      gsStage.stage = VK_SHADER_STAGE_GEOMETRY_BIT;\n"
        "    }\n"
    ),
    "src/dxvk/dxvk_meta_resolve.h": "    VkShaderModule m_shaderGeom  = VK_NULL_HANDLE;\n",
    "src/dxvk/dxvk_meta_resolve.cpp": (
        "    } else {\n"
        "      m_shaderVert = createShaderModule(dxvk_fullscreen_vert);\n"
        "      m_shaderGeom = createShaderModule(dxvk_fullscreen_geom);\n"
        "    }\n"
        "    if (m_shaderGeom) {\n"
        "      gsStage.stage = VK_SHADER_STAGE_GEOMETRY_BIT;\n"
        "    }\n"
    ),
}

def apply_replace(target_dict, path, old, new):
    text = target_dict[path]
    if text.count(old) < 1:
        fail(f"patch anchor did not match {path}: {old[:60]!r}")
    target_dict[path] = text.replace(old, new, 1)

# Execute the actual geometryShader patch snippet from prepare.py by locating its section
m = re.search(
    r'(DEV = "src/d3d11/d3d11_device\.cpp"\n.*?)(?=replace\(DEV, "enabled\.core\.features\.fillModeNonSolid)',
    prep,
    re.S,
)
if not m:
    fail("could not isolate geometryShader patch block in prepare.py")
gs_block = m.group(1)

ns = {
    "replace": lambda path, old, new, count=1: apply_replace(sample, path, old, new),
}
exec(gs_block, ns)

dev_out = sample["src/d3d11/d3d11_device.cpp"]
if re.search(r'geometryShader\s*=\s*VK_TRUE', dev_out):
    fail("patched d3d11_device.cpp still forces geometryShader = VK_TRUE")
if "enabled.core.features.geometryShader                          = supported.core.features.geometryShader;" not in dev_out:
    fail("patched d3d11_device.cpp does not gate geometryShader on supported")
if dev_out.count("return E_NOTIMPL;") != 2:
    fail(f"expected 2 E_NOTIMPL guards in patched d3d11_device.cpp, got {dev_out.count('return E_NOTIMPL;')}")

for meta in ("src/dxvk/dxvk_meta_blit.cpp", "src/dxvk/dxvk_meta_copy.cpp", "src/dxvk/dxvk_meta_resolve.cpp"):
    out = sample[meta]
    if "if (m_hasGeometryShader)\n        m_shaderGeom = createShaderModule(dxvk_fullscreen_geom);" not in out:
        fail(f"patched {meta} does not guard m_shaderGeom creation")
    if "if (m_shaderGeom && m_hasGeometryShader) {" not in out:
        fail(f"patched {meta} does not guard gsStage with m_hasGeometryShader")
for hdr in ("src/dxvk/dxvk_meta_blit.h", "src/dxvk/dxvk_meta_copy.h", "src/dxvk/dxvk_meta_resolve.h"):
    if "bool           m_hasGeometryShader = false;" not in sample[hdr]:
        fail(f"patched {hdr} does not declare m_hasGeometryShader")

# 4. If a DXVK source tree is available via DXVK_SRC or third_party/dxvk-native, verify anchors match it too
dxvk_src_env = os.environ.get("DXVK_SRC")
ref_dxvk = pathlib.Path(dxvk_src_env) if dxvk_src_env else root / "third_party" / "dxvk-native"
if ref_dxvk.is_dir():
    real_files = {}
    for rel in sample:
        p = ref_dxvk / rel
        if p.is_file():
            real_files[rel] = p.read_text(encoding="utf-8").replace("\r\n", "\n")
    if len(real_files) == len(sample):
        ns_real = {
            "replace": lambda path, old, new, count=1: apply_replace(real_files, path, old, new),
        }
        exec(gs_block, ns_real)
        if re.search(r'geometryShader\s*=\s*VK_TRUE', real_files["src/d3d11/d3d11_device.cpp"]):
            fail("real DXVK reference still has geometryShader = VK_TRUE after patch")
        print("OK: anchors also verified against reference dxvk-src")
    else:
        print(f"[SKIP] DXVK reference check skipped: {ref_dxvk} is missing expected source files")
else:
    print(f"[SKIP] DXVK reference check skipped: {ref_dxvk} not found (set DXVK_SRC to verify anchors)")

# 5. Check test_failure.sh
tf = test_failure_sh.read_text(encoding="utf-8")
features_block = re.search(r'echo "== features".*?result features', tf, re.S)
if not features_block:
    fail("could not find features case in test_failure.sh")
if "geometryShader" in features_block.group(0):
    fail("test_failure.sh features case still expects geometryShader to fail")
if not re.search(r'start no-geometry-shader HP_DXVK_LACKS=geometryShader\b', tf):
    fail("test_failure.sh missing no-geometry-shader case with HP_DXVK_LACKS=geometryShader")

print("PASS: geometryShader is optional in prepare.py and test_failure.sh")
PYEOF

CHECK_PY="$TMP/check.py"
ROOT_ARG="$ROOT"
if command -v cygpath >/dev/null 2>&1; then
  CHECK_PY=$(cygpath -w "$CHECK_PY")
  ROOT_ARG=$(cygpath -w "$ROOT_ARG")
fi
"$PY" "$CHECK_PY" "$ROOT_ARG"
