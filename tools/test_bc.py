#!/usr/bin/env python3
"""gfx/bc.cpp against Pillow's BCn decoder, on random blocks and game textures.

Run it with a Python that has Pillow:  python -X utf8 port/tools/test_bc.py

What it checks:
  1. random blocks of every BC format but BC6H, with sizes that are not
     multiples of 4, 1x1 and 2x1 levels, mip chains with several layers and
     padded source and destination rows;
  2. BC7 block by block: every mode, every partition, every rotation and
     index selector, and the reserved mode;
  3. textures read from the installed games (read only, never copied), every
     mip level;
  4. the test itself: a copy of the decoder with one damaged table has to fail;
  5. the safety net of gfx/hp_d3d11.cpp on a WARP device (test_bc_net.cpp);
  6. levels whose last byte is the last byte of a page, with the next page not
     readable: the decoder must not read past the data (Windows only).

Pillow is the only reference. The output has to be equal byte for byte, except
for the SNORM formats, where the specification leaves the rounding open (1)
and where Pillow is handed -127 for an endpoint -128 (the same value, -1.0).
BC6H is not written in bc.cpp: the test only checks that it says so.

The games are looked for in the usual Steam libraries; FFGAME_DIRS (separated
by ';') replaces the list. Without them the random blocks still run.
"""
import glob
import itertools
import os
import pathlib
import random
import shutil
import struct
import subprocess
import sys
import time

from PIL import Image

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
GFX = ROOT / "gfx"
WORK = ROOT / "build" / "test-bc"
CXX = os.environ.get("CXX") or r"C:/msys64/ucrt64/bin/g++.exe"
EXE = ".exe" if os.name == "nt" else ""

NAMES = ["I", "II", "III", "IV", "V", "VI"]
GAME_DIRS = [p for p in os.environ.get("FFGAME_DIRS", "").split(";") if p] or [
    "%s:/%s/steamapps/common/FINAL FANTASY %sPR" % (drive, lib, "" if n == "I" else n + " ")
    for n in NAMES for drive, lib in (("E", "SteamLibrary"), ("D", "Steam"))
]

# DXGI format: (block bytes, bytes per decompressed pixel)
FORMATS = {70: (8, 4), 71: (8, 4), 72: (8, 4), 73: (16, 4), 74: (16, 4), 75: (16, 4),
           76: (16, 4), 77: (16, 4), 78: (16, 4), 79: (8, 1), 80: (8, 1), 81: (8, 1),
           82: (16, 2), 83: (16, 2), 84: (16, 2), 97: (16, 4), 98: (16, 4), 99: (16, 4)}
FAMILY = {**{f: "BC1" for f in (70, 71, 72)}, **{f: "BC2" for f in (73, 74, 75)},
          **{f: "BC3" for f in (76, 77, 78)}, **{f: "BC4" for f in (79, 80, 81)},
          **{f: "BC5" for f in (82, 83, 84)}, **{f: "BC7" for f in (97, 98, 99)}}
SNORM = (81, 84)

HARNESS = r"""
// Records on stdin: fmt, width, height, src_pitch, dst_pad, length, blocks.
// For each one: a flag byte and, if decompressed, height rows of
// width * bpp + dst_pad bytes. "bench" instead times every record. "edge"
// (Windows) puts each level at the very end of a page, with the next page not
// readable: reading one byte past the data ends the program.
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>
#ifdef _WIN32
#include <fcntl.h>
#include <io.h>
#include <windows.h>
#endif
#include "bc.h"

int main(int argc, char** argv) {
#ifdef _WIN32
  _setmode(_fileno(stdin), _O_BINARY);
  _setmode(_fileno(stdout), _O_BINARY);
  SetErrorMode(SEM_FAILCRITICALERRORS | SEM_NOGPFAULTERRORBOX);  // a crash opens no window
#endif
  const bool bench = argc > 1 && !std::strcmp(argv[1], "bench");
  const bool edge = argc > 1 && !std::strcmp(argv[1], "edge");
  uint32_t head[6];
  while (std::fread(head, 4, 6, stdin) == 6) {
    const uint32_t fmt = head[0], w = head[1], h = head[2], src_pitch = head[3], pad = head[4], len = head[5];
    std::vector<uint8_t> in(len);  // exactly the bytes of the level
    if (std::fread(in.data(), 1, len, stdin) != len) return 2;
    uint32_t target = 0, bpp = 0;
    hpbc::bc_target_format(fmt, &target, &bpp);
    const size_t pitch = static_cast<size_t>(w) * bpp + pad;
    std::vector<uint8_t> out(pitch * h + 64, 0xCD);
    if (bench) {
      using clock = std::chrono::steady_clock;
      const auto t0 = clock::now();
      double secs = 0;
      uint64_t runs = 0;
      do {
        hpbc::decompress_level(fmt, in.data(), w, h, out.data(), static_cast<uint32_t>(pitch), src_pitch);
        runs++;
        secs = std::chrono::duration<double>(clock::now() - t0).count();
      } while (secs < 0.5);
      std::printf("%u %.0f\n", fmt, static_cast<double>(runs) * w * h * bpp / secs / 1e6);
      continue;
    }
    const uint8_t* src = in.data();
#ifdef _WIN32
    uint8_t* pages = nullptr;
    if (edge) {
      SYSTEM_INFO si;
      GetSystemInfo(&si);
      const size_t page = si.dwPageSize, span = (len + page - 1) / page * page;
      pages = static_cast<uint8_t*>(VirtualAlloc(nullptr, span + page, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
      DWORD old = 0;
      if (!pages || !VirtualProtect(pages + span, page, PAGE_NOACCESS, &old)) return 4;
      std::memcpy(pages + span - len, in.data(), len);
      src = pages + span - len;
    }
#endif
    const bool good = hpbc::decompress_level(fmt, src, w, h, out.data(), static_cast<uint32_t>(pitch), src_pitch);
#ifdef _WIN32
    if (pages) VirtualFree(pages, 0, MEM_RELEASE);
#endif
    for (size_t i = pitch * h; i < out.size(); i++)
      if (out[i] != 0xCD) return 3;  // wrote past the last row
    const uint8_t flag = good ? 1 : 0;
    std::fwrite(&flag, 1, 1, stdout);
    if (good) std::fwrite(out.data(), 1, pitch * h, stdout);
  }
  return 0;
}
"""


def env_for_cxx():
    env = dict(os.environ)
    where = os.path.dirname(CXX)
    if where:
        env["PATH"] = where + os.pathsep + env.get("PATH", "")
    return env


def compile_exe(out, sources, extra=(), libs=()):
    cmd = [CXX, "-std=c++17", "-O2", "-o", str(out)] + list(extra) + [str(s) for s in sources] + list(libs)
    r = subprocess.run(cmd, env=env_for_cxx(), capture_output=True, text=True)
    if r.returncode:
        sys.exit("compile failed: %s\n%s" % (" ".join(cmd), r.stderr[-4000:]))
    if r.stderr.strip():
        print(r.stderr[-2000:])


def build_harness(source_dir, name):
    WORK.mkdir(parents=True, exist_ok=True)
    main_cpp = WORK / "harness.cpp"
    main_cpp.write_text(HARNESS, encoding="ascii")
    exe = WORK / (name + EXE)
    compile_exe(exe, [main_cpp, source_dir / "bc.cpp"], ["-Wall", "-static", "-I", str(source_dir)])
    return exe


def level_size(fmt, w, h):
    return ((w + 3) // 4) * ((h + 3) // 4) * FORMATS[fmt][0]


def without_minus_128(data):
    """SNORM blocks with endpoints -128 written as -127: both mean -1.0 in the
    format's rules, and Pillow does not apply that. An endpoint is left alone
    if rewriting it would change which of the two tables the block uses."""
    out = bytearray(data)
    for i in range(0, len(out), 8):
        a0, a1 = ((b ^ 0x80) - 128 for b in out[i:i + 2])
        b0, b1 = max(a0, -127), max(a1, -127)
        if (b0 > b1) == (a0 > a1):
            out[i], out[i + 1] = b0 & 0xFF, b1 & 0xFF
    return bytes(out)


def pillow(fmt, w, h, data):
    """The bytes bc.cpp should give for one tightly packed level."""
    family = FAMILY[fmt]
    if fmt in SNORM:
        data = without_minus_128(data)
    if family in ("BC1", "BC2", "BC3", "BC7"):
        n, name = {"BC1": (1, "DXT1"), "BC2": (2, "DXT3"), "BC3": (3, "DXT5"), "BC7": (7, "BC7")}[family]
        return Image.frombytes("RGBA", (w, h), data, "bcn", n, name).tobytes()
    if family == "BC4":
        if fmt != 81:
            return Image.frombytes("L", (w, h), data, "bcn", 4, "BC4").tobytes()
        # Pillow only reads the sign for BC5: put the block in its red half.
        both = b"".join(data[i:i + 8] + bytes(8) for i in range(0, len(data), 8))
        return Image.frombytes("RGB", (w, h), both, "bcn", 5, "BC5S").tobytes()[0::3]
    rgb = Image.frombytes("RGB", (w, h), data, "bcn", 5, "BC5S" if fmt == 84 else "BC5").tobytes()
    out = bytearray(w * h * 2)
    out[0::2] = rgb[0::3]
    out[1::2] = rgb[1::3]
    return bytes(out)


def first_difference(fmt, got, want):
    """None if they match, else (offset, got, want)."""
    if fmt in SNORM:  # Pillow gives signed values offset by 128
        for i, (g, w) in enumerate(zip(got, want)):
            if abs((g ^ 0x80) - w) > 1:
                return i, g ^ 0x80, w
    elif got != want:
        i = next(i for i, (g, w) in enumerate(zip(got, want)) if g != w)
        return i, got[i], want[i]
    return None


class Case:
    def __init__(self, what, fmt, w, h, data, src_pitch=0, dst_pad=0):
        self.what, self.fmt, self.w, self.h = what, fmt, w, h
        self.data, self.src_pitch, self.dst_pad = data, src_pitch, dst_pad

    def record(self):
        return struct.pack("<6I", self.fmt, self.w, self.h, self.src_pitch, self.dst_pad,
                           len(self.data)) + self.data

    def packed(self):
        """The level without source padding, as Pillow wants it."""
        if not self.src_pitch:
            return self.data
        row = ((self.w + 3) // 4) * FORMATS[self.fmt][0]
        return b"".join(self.data[y * self.src_pitch:y * self.src_pitch + row]
                        for y in range((self.h + 3) // 4))


def run_cases(exe, cases, *args):
    """Returns the list of failures of the given cases."""
    r = subprocess.run([str(exe), *args], input=b"".join(c.record() for c in cases),
                       capture_output=True, env=env_for_cxx())
    if r.returncode:
        return ["harness exit code %d" % r.returncode]
    out, pos, bad = r.stdout, 0, []
    for c in cases:
        flag = out[pos]
        pos += 1
        if not flag:
            bad.append("%s: fmt %d %dx%d not decompressed" % (c.what, c.fmt, c.w, c.h))
            continue
        bpp = FORMATS[c.fmt][1]
        row = c.w * bpp
        pitch = row + c.dst_pad
        block = out[pos:pos + pitch * c.h]
        pos += pitch * c.h
        got = block
        if c.dst_pad:
            got = b"".join(block[y * pitch:y * pitch + row] for y in range(c.h))
            if any(block[y * pitch + row:(y + 1) * pitch] != b"\xcd" * c.dst_pad for y in range(c.h)):
                bad.append("%s: fmt %d %dx%d wrote between the rows" % (c.what, c.fmt, c.w, c.h))
        diff = first_difference(c.fmt, got, pillow(c.fmt, c.w, c.h, c.packed()))
        if diff:
            at = diff[0] // bpp
            bad.append("%s: fmt %d %dx%d pixel (%d,%d) channel %d is %d, Pillow gives %d"
                       % (c.what, c.fmt, c.w, c.h, at % c.w, at // c.w, diff[0] % bpp, diff[1], diff[2]))
    return bad


def random_cases(seed, rounds):
    rng = random.Random(seed)
    sizes = [(1, 1), (2, 1), (1, 2), (4, 4), (5, 3), (3, 7), (13, 7), (17, 17), (36, 28), (128, 64)]
    cases = []
    for fmt in FORMATS:
        size = FORMATS[fmt][0]
        for _ in range(rounds):
            for w, h in sizes:
                cases.append(Case("random", fmt, w, h, rng.randbytes(level_size(fmt, w, h))))
        # endpoint orders that switch the interpolation tables
        for a0, a1 in ((255, 0), (0, 255), (10, 200), (200, 10), (7, 7), (128, 127),
                       (127, 128), (128, 129), (129, 128), (0, 0), (255, 255)):
            blocks = bytearray(rng.randbytes(size * 64))
            for i in range(0, len(blocks), size):
                blocks[i], blocks[i + 1] = a0, a1
                if size == 16:
                    blocks[i + 8], blocks[i + 9] = a0, a1
            cases.append(Case("endpoints %d,%d" % (a0, a1), fmt, 32, 32, bytes(blocks)))
        # a whole texture: three layers, every mip down to 1x1
        for layer in range(3):
            w, h = 40, 24
            while True:
                cases.append(Case("layer %d mip chain" % layer, fmt, w, h, rng.randbytes(level_size(fmt, w, h))))
                if w == 1 and h == 1:
                    break
                w, h = max(1, w // 2), max(1, h // 2)
        # rows of blocks further apart than they are long, and padded output
        for w, h in ((21, 11), (2, 1)):
            row = ((w + 3) // 4) * size
            pitch = row + 24
            data = rng.randbytes(pitch * ((h + 3) // 4 - 1) + row)
            cases.append(Case("padded rows", fmt, w, h, data, src_pitch=pitch, dst_pad=12))
    return cases


def bc7_block(rng, mode, partition=None, rotation=None, selector=None):
    v = rng.getrandbits(128)

    def put(pos, width, value):
        nonlocal v
        v = (v & ~(((1 << width) - 1) << pos)) | (value << pos)

    put(0, mode + 1, 1 << mode)
    pos = mode + 1
    if partition is not None:
        put(pos, 4 if mode == 0 else 6, partition)
    if rotation is not None:
        put(pos, 2, rotation)
    if selector is not None:
        put(pos + 2, 1, selector)
    return v.to_bytes(16, "little")


def bc7_cases(seed):
    rng = random.Random(seed)
    cases = []

    def add(what, blocks):
        cases.append(Case(what, 98, 4 * len(blocks), 4, b"".join(blocks)))

    for mode in range(8):
        add("BC7 mode %d" % mode, [bc7_block(rng, mode) for _ in range(600)])
        for p in range({0: 16, 1: 64, 2: 64, 3: 64, 7: 64}.get(mode, 0)):
            add("BC7 mode %d partition %d" % (mode, p), [bc7_block(rng, mode, partition=p) for _ in range(12)])
    for rot in range(4):
        for sel in range(2):
            add("BC7 mode 4 rotation %d selector %d" % (rot, sel),
                [bc7_block(rng, 4, rotation=rot, selector=sel) for _ in range(40)])
        add("BC7 mode 5 rotation %d" % rot, [bc7_block(rng, 5, rotation=rot) for _ in range(40)])
    add("BC7 reserved mode", [b"\x00" + rng.randbytes(15) for _ in range(8)])
    return cases


# ---- textures of the installed games (UnityFS, serialized file version 21) ----

def lz4_block(data, expected):
    out = bytearray()
    i, n = 0, len(data)
    while i < n:
        token = data[i]
        i += 1
        lit = token >> 4
        if lit == 15:
            while True:
                b = data[i]
                i += 1
                lit += b
                if b != 255:
                    break
        out += data[i:i + lit]
        i += lit
        if i >= n:
            break
        off = data[i] | (data[i + 1] << 8)
        i += 2
        length = token & 15
        if length == 15:
            while True:
                b = data[i]
                i += 1
                length += b
                if b != 255:
                    break
        length += 4
        start = len(out) - off
        if off >= length:
            out += out[start:start + length]
        else:
            out += (bytes(out[start:]) * (length // off + 1))[:length]
    if len(out) != expected:
        raise ValueError("lz4 block of the wrong size")
    return bytes(out)


class Bundle:
    """A UnityFS file; blocks are decompressed only when something reads them."""

    def __init__(self, f):
        self.f = f
        head = f.read(4096)
        if not head.startswith(b"UnityFS\0"):
            raise ValueError("not UnityFS")
        p = 12
        p = head.index(b"\0", p) + 1
        p = head.index(b"\0", p) + 1
        _, packed, unpacked, flags = struct.unpack_from(">qIII", head, p)
        p = (p + 20 + 15) & ~15
        if flags & 0x80:
            raise ValueError("block table at the end")
        f.seek(p)
        info = f.read(packed)
        if flags & 0x3F:
            info = lz4_block(info, unpacked)
        count, = struct.unpack_from(">I", info, 16)
        q, self.blocks, offset, where = 20, [], 0, p + packed
        for _ in range(count):
            us, cs, bf = struct.unpack_from(">IIH", info, q)
            q += 10
            if (bf & 0x3F) not in (0, 2, 3):
                raise ValueError("compression %d" % (bf & 0x3F))
            self.blocks.append((offset, us, where, cs, bf & 0x3F))
            offset += us
            where += cs
        count, = struct.unpack_from(">I", info, q)
        q += 4
        self.nodes = {}
        for _ in range(count):
            off, size, _ = struct.unpack_from(">qqI", info, q)
            q += 20
            end = info.index(b"\0", q)
            self.nodes[info[q:end].decode("utf-8", "replace")] = (off, size)
            q = end + 1
        self.cache = {}

    def read(self, node, offset, size):
        base, total = self.nodes[node]
        if offset < 0 or size < 0 or offset + size > total:
            raise ValueError("read outside the node")
        lo, hi = base + offset, base + offset + size
        parts = []
        for index, (start, us, where, cs, kind) in enumerate(self.blocks):
            if start + us <= lo or start >= hi:
                continue
            block = self.cache.get(index)
            if block is None:
                self.f.seek(where)
                raw = self.f.read(cs)
                block = self.cache[index] = lz4_block(raw, us) if kind else raw
            parts.append(block[max(0, lo - start):hi - start])
        return b"".join(parts)


class Reader:
    def __init__(self, data, pos=0):
        self.d, self.p = data, pos

    def take(self, fmt):
        v = struct.unpack_from("<" + fmt, self.d, self.p)
        self.p += struct.calcsize("<" + fmt)
        return v[0] if len(v) == 1 else v

    def align(self):
        self.p = (self.p + 3) & ~3

    def skip_text(self):
        self.p = self.d.index(b"\0", self.p) + 1


def serialized_textures(data):
    """Offsets and sizes of the Texture2D objects of a serialized file."""
    if len(data) < 20:
        return []
    _, _, version, start = struct.unpack_from(">IIII", data, 0)
    if version != 21 or data[16] != 0:
        return []
    r = Reader(data, 20)
    r.skip_text()                              # Unity version
    r.take("i")                                # platform
    has_tree = r.take("B")
    classes = []
    for _ in range(r.take("i")):
        class_id = r.take("i")
        r.take("B")
        r.take("h")
        r.p += 32 if class_id == 114 else 16   # script id and type hash
        if has_tree:
            nodes, strings = r.take("ii")
            r.p += nodes * 32 + strings
            dependencies = r.take("i")
            r.p += 4 * dependencies
        classes.append(class_id)
    out = []
    for _ in range(r.take("i")):
        r.align()
        _, offset, size, type_index = r.take("qIIi")
        if classes[type_index] == 28:
            out.append((start + offset, size))
    return out


def texture_object(data):
    """(width, height, TextureFormat, mips, layers, inline bytes, stream) of a Texture2D."""
    r = Reader(data)
    name_length = r.take("i")
    r.p += name_length
    r.align()
    r.p += 8                                   # fallback format and flag
    w, h, _, fmt, mips = r.take("iiiii")
    r.p += 8                                   # readable flags, streaming priority
    layers = r.take("i")
    r.p += 4 * 9                               # dimension, sampler (6), lightmap, colour space
    length = r.take("i")
    inline = r.d[r.p:r.p + length]
    r.p += length
    r.align()
    stream_offset, stream_size, path_length = r.take("IIi")
    path = r.d[r.p:r.p + path_length].decode("utf-8", "replace")
    return w, h, fmt, mips, layers, inline, (stream_offset, stream_size, path)


# Unity TextureFormat -> DXGI
UNITY = {10: 71, 12: 77, 25: 98, 26: 80, 27: 83}
UNITY_BC6H = 24


def game_textures(folder, per_format, seconds):
    """Up to per_format textures of each BC format: {dxgi: [(w, h, mips, layers, bytes)]}."""
    found, bc6h, skipped = {}, 0, []
    bundles = []
    for data_dir in glob.glob(os.path.join(glob.escape(folder), "*_Data")):
        bundles += glob.glob(os.path.join(glob.escape(data_dir), "StreamingAssets", "**", "*.bundle"),
                             recursive=True)

    def rank(path):  # the ones likely to hold textures first
        name = os.path.basename(path)
        return ("texture" not in name, "battle" not in name and "common" not in name,
                -os.path.getsize(path))

    deadline = time.monotonic() + seconds
    for path in sorted(bundles, key=rank):
        if found and time.monotonic() > deadline:
            break
        try:
            with open(path, "rb") as f:
                bundle = Bundle(f)
                for node, (_, size) in bundle.nodes.items():
                    if node.endswith((".resS", ".resource")):
                        continue
                    data = bundle.read(node, 0, size)
                    for offset, length in serialized_textures(data):
                        w, h, fmt, mips, layers, inline, stream = texture_object(data[offset:offset + length])
                        if fmt == UNITY_BC6H:
                            bc6h += 1
                            continue
                        dxgi = UNITY.get(fmt)
                        if dxgi is None or len(found.get(dxgi, [])) >= per_format:
                            continue
                        pixels = inline
                        if not pixels and stream[1]:
                            pixels = bundle.read(stream[2].rsplit("/", 1)[-1], stream[0], stream[1])
                        found.setdefault(dxgi, []).append((w, h, mips, max(1, layers), pixels))
        except (ValueError, KeyError, IndexError, struct.error) as error:
            skipped.append("%s: %s" % (os.path.basename(path), error))
    return found, bc6h, skipped


def game_cases():
    cases, failures, seen = [], [], set()
    for folder in GAME_DIRS:
        name = os.path.basename(folder.rstrip("/\\"))
        if not os.path.isdir(folder) or name in seen:
            continue
        seen.add(name)
        found, bc6h, skipped = game_textures(folder, per_format=4, seconds=8)
        summary = []
        for fmt, textures in sorted(found.items()):
            levels = 0
            for w, h, mips, layers, pixels in textures:
                pos = 0
                for _ in range(layers):
                    mw, mh = w, h
                    for _ in range(mips):
                        n = level_size(fmt, mw, mh)
                        if pos + n <= len(pixels):
                            cases.append(Case(name, fmt, mw, mh, pixels[pos:pos + n]))
                            levels += 1
                        pos += n
                        mw, mh = max(1, mw // 2), max(1, mh // 2)
                if pos != len(pixels):
                    failures.append("%s: a %s texture of %dx%d has %d bytes, its mips add up to %d"
                                    % (name, FAMILY[fmt], w, h, len(pixels), pos))
            summary.append("%s %d textures, %d levels" % (FAMILY[fmt], len(textures), levels))
        notes = ["%d BC6H" % bc6h] if bc6h else []
        notes += ["%d bundles not readable, e.g. %s" % (len(skipped), skipped[0])] if skipped else []
        print("  %s: %s" % (name, "; ".join(summary + notes) or "no compressed texture read"))
        if not found:
            failures.append("%s: the game is there but no compressed texture could be read" % name)
        if bc6h:
            failures.append("%s: %d BC6H textures and bc.cpp does not decompress BC6H" % (name, bc6h))
    if not seen:
        print("  no game folder found: random blocks only")
    return cases, failures


def check_page_end(exe):
    """Levels that end where their page ends, the next one not readable."""
    if os.name != "nt":
        print("end of page: needs VirtualAlloc, not run here")
        return []
    rng = random.Random(5)
    failures = []
    for fmt, (size, _) in FORMATS.items():
        cases = [Case("end of page", fmt, w, h, rng.randbytes(level_size(fmt, w, h)))
                 for w, h in ((4, 4), (1, 1), (5, 3), (128, 64))]
        pitch = 6 * size + 24                   # 21x11: six blocks by three, rows apart
        cases.append(Case("end of page, padded rows", fmt, 21, 11, rng.randbytes(2 * pitch + 6 * size),
                          src_pitch=pitch))
        failures += ["end of page, fmt %d: %s" % (fmt, f) for f in run_cases(exe, cases, "edge")]
    print("end of page: %d formats" % len(FORMATS))
    return failures


def check_bc6h(exe):
    failures = []
    for fmt in (94, 95, 96):
        record = struct.pack("<6I", fmt, 4, 4, 0, 0, 16) + bytes(16)
        r = subprocess.run([str(exe)], input=record, capture_output=True, env=env_for_cxx())
        if r.returncode or r.stdout != b"\x00":
            failures.append("fmt %d (BC6H) should be refused" % fmt)
    return failures


MUTATIONS = [
    ("a partition table", "bc7tables.h", "{0,0,1,1,0,0,1,1,0,0,1,1,0,0,1,1},", "{0,0,1,1,0,0,1,1,0,0,1,1,0,1,0,1},"),
    ("an anchor table", "bc7tables.h", "15,  2,  8,  2,  2,  8,  8, 15,", "15,  2,  8,  2,  2,  8, 15, 15,"),
    ("a BC7 weight", "bc.cpp", "{0, 9, 18, 27, 37, 46, 55, 64}", "{0, 9, 18, 27, 36, 46, 55, 64}"),
    ("the alpha table", "bc.cpp", "(sel - 1) * a1) / 7;\n    if", "(sel - 1) * a1) / 8;\n    if"),
    ("the colour table", "bc.cpp", "(2 * a.g + b.g) / 3", "(2 * a.g + b.g + 1) / 3"),
]


def check_mutations():
    failures = []
    cases = random_cases(7, 1) + bc7_cases(7)
    for what, filename, old, new in MUTATIONS:
        where = WORK / "mutant"
        where.mkdir(parents=True, exist_ok=True)
        for name in ("bc.cpp", "bc.h", "bc7tables.h"):
            shutil.copy(GFX / name, where / name)
        text = (where / filename).read_text(encoding="utf-8")
        if old not in text:
            failures.append("mutation of %s: text not found in %s" % (what, filename))
            continue
        (where / filename).write_text(text.replace(old, new, 1), encoding="utf-8")
        if not run_cases(build_harness(where, "mutant"), cases):
            failures.append("damaging %s goes unnoticed" % what)
    return failures


def speed(exe):
    rng = random.Random(3)
    records = [Case("speed", fmt, 1024, 1024, rng.randbytes(level_size(fmt, 1024, 1024)))
               for fmt in (71, 77, 80, 83)]
    records.append(Case("speed", 98, 1024, 1024,
                        b"".join(bc7_block(rng, rng.randrange(8)) for _ in range(256 * 256))))
    r = subprocess.run([str(exe), "bench"], input=b"".join(c.record() for c in records),
                       capture_output=True, env=env_for_cxx())
    print("speed on this PC, one core, MB of decompressed pixels per second:")
    print("  " + ", ".join("%s %s" % (FAMILY[int(f)], v) for f, v in
                           (line.split() for line in r.stdout.decode().splitlines())))


def safety_net():
    """gfx/hp_d3d11.cpp on a WARP device: Windows only."""
    if os.name != "nt":
        print("safety net: needs Direct3D 11 (WARP), not run here")
        return []
    exe = WORK / "net.exe"
    compile_exe(exe, [HERE / "test_bc_net.cpp", GFX / "bc.cpp"], ["-w", "-static", "-I", str(GFX)],
                ["-ld3d11", "-ldxgi", "-ldxguid", "-luuid"])
    r = subprocess.run([str(exe)], capture_output=True, text=True, env=env_for_cxx(), timeout=300, cwd=str(WORK))
    print(r.stdout.rstrip())
    return [] if r.returncode == 0 else ["safety net: exit code %d %s" % (r.returncode, r.stderr[-800:])]


def main():
    t0 = time.monotonic()
    exe = build_harness(GFX, "bc_test")

    cases = random_cases(1, 4)
    failures = run_cases(exe, cases)
    print("random blocks: %d levels of %d formats" % (len(cases), len(FORMATS)))
    cases = bc7_cases(2)
    failures += run_cases(exe, cases)
    print("BC7 by mode and partition: %d rows of blocks" % len(cases))
    failures += check_bc6h(exe)
    failures += check_page_end(exe)

    print("game textures:")
    cases, bad = game_cases()
    failures += bad
    if cases:
        failures += run_cases(exe, cases)
        print("  %d levels compared" % len(cases))

    failures += check_mutations()
    print("damaged tables: %d tried" % len(MUTATIONS))
    speed(exe)
    failures += safety_net()

    for f in failures[:30]:
        print("FAIL", f)
    print("%s in %.0f s" % ("%d FAILURES" % len(failures) if failures else "OK", time.monotonic() - t0))
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
