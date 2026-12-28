#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Compares the walk table in runtime/src/walk.c with a PE module (GameAssembly.dll) and disassembles
every site for each option, including the six walk/run magnification floats and their margins.

Usage: python port/tools/check_walk_table.py RUTA_DLL
Exit 0 only if header, now bytes, lengths, instruction boundaries and the six magnification
values (0.915099/1.830198, 1.201/2.402, 1.830198/3.714212) all match, and so do the facts of the DLL
that the new sites of option 80 rely on (FACTS).
Exit 2 if the DLL is missing or cannot be read as a PE32+ image.
"""
import os
import re
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
WALK_C = os.path.normpath(os.path.join(HERE, "..", "runtime", "src", "walk.c"))
WALK_H = os.path.normpath(os.path.join(HERE, "..", "runtime", "src", "walk.h"))
OPTIONS = ("ahora", "60", "80", "120")

# The four magnification sites, what they hold now, the nominal float of each option and the chosen float
# (60 and 120 end the cell 2 to 4.4 ms before its last frame; 80, with the time in steps of 1/120 s, 0.2 ms).
MAG_SITES = {
    0xE91C5B: ("correr", 2.4, {"60": (1.8, 1.830198), "80": (2.4, 2.402), "120": (3.6, 3.714212)}),
    0xE91C71: ("andar", 1.2, {"60": (0.9, 0.915099), "80": (1.2, 1.201), "120": (1.8, 1.830198)}),
    0xE91F22: ("correr", 2.4, {"60": (1.8, 1.830198), "80": (2.4, 2.402), "120": (3.6, 3.714212)}),
    0xE91F3A: ("andar", 1.2, {"60": (0.9, 0.915099), "80": (1.2, 1.201), "120": (1.8, 1.830198)}),
}

# What the patched bytes rely on and do not hold themselves: (RVA, bytes in the DLL, why).
FACTS = (
    (0x606E59, "488b0d5079c50148c784249800000000000000f6812f01000002740e83b9e0000000007505e82de6bbff",
     "ConvertScreenPosToMainGamePos already runs the class-init guard that the patch at 0x607006 goes over"),
    (0x606E45, "7512", "and the only branch before it lands on it"),
    (0x1AC8348, "00004040", "3.0f in .rdata"),
    (0x6074C1, "837c246806", "the cmp ppu, 6 before the two bytes at 0x6074C6"),
    (0xE89FA1, "e8eacf6300", "call Time.get_deltaTime right before the rounded step"),
    (0x606607, "f3440f1008", "movss xmm9, [rax]: screen x, the result of WorldToScreenPoint"),
    (0xE37764, "807b0400740af30f1003",
     "Nullable<float>.get_Value: has-value byte at +4, value at +0, as 0x6065FF reads them"),
    (0xFC2450 + 10, "48c7410c01000000", "RenderTextureDescriptor's constructor writes the whole struct itself"),
)


def strip_comments(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    text = re.sub(r"//[^\n]*", "", text)
    return text


def parse_bytes(s):
    out = []
    for tok in s.split(","):
        tok = tok.strip()
        if not tok:
            continue
        if not re.fullmatch(r"0x[0-9A-Fa-f]{1,2}", tok):
            raise ValueError("byte no valido: %r" % tok)
        out.append(int(tok, 16))
    return out


def parse_walk_c():
    src = open(WALK_C, encoding="utf-8").read()
    hdr = open(WALK_H, encoding="utf-8").read()
    m = re.search(r"#define\s+W64_WALK_SITE_MAX\s+(\d+)", hdr)
    if not m:
        raise ValueError("W64_WALK_SITE_MAX no esta en walk.h")
    site_max = int(m.group(1))
    clean = strip_comments(src)

    m = re.search(r"g_sites\s*\[\s*\]\s*=\s*\{(.*?)\n\};", clean, re.S)
    if not m:
        raise ValueError("no se encuentra g_sites[] en walk.c")
    body = m.group(1)
    pat = re.compile(
        r"\{\s*(0x[0-9A-Fa-f]+)[uU]?\s*,\s*(\d+)\s*,"
        r"\s*\{([^{}]*)\}\s*,\s*\{([^{}]*)\}\s*,\s*\{([^{}]*)\}\s*,\s*\{([^{}]*)\}\s*,?\s*\}"
    )
    sites = []
    for sm in pat.finditer(body):
        rva = int(sm.group(1), 16)
        n = int(sm.group(2))
        arrays = [parse_bytes(sm.group(k)) for k in (3, 4, 5, 6)]
        for col, arr in zip(("now", "opt60", "opt80", "opt120"), arrays):
            if len(arr) != n:
                raise ValueError(
                    "RVA %#x: len=%d pero %s tiene %d bytes" % (rva, n, col, len(arr))
                )
        sites.append({
            "rva": rva,
            "len": n,
            "ahora": bytes(arrays[0]),
            "60": bytes(arrays[1]),
            "80": bytes(arrays[2]),
            "120": bytes(arrays[3]),
        })
    if not sites:
        raise ValueError("g_sites[] esta vacio o no se puede leer")

    m = re.search(r"g_walk_mods\s*\[\s*\]\s*=\s*\{(.*?)\n\};", clean, re.S)
    if not m:
        raise ValueError("no se encuentra g_walk_mods[] en walk.c")
    mm = re.search(
        r'\{\s*"([^"]+)"\s*,\s*(0x[0-9A-Fa-f]+)[uU]?\s*,\s*(0x[0-9A-Fa-f]+)[uU]?\s*,'
        r"\s*g_sites\s*,\s*(\d+)\s*\}",
        m.group(1),
    )
    if not mm:
        raise ValueError("no se encuentra el modulo de g_walk_mods[]")
    module = {
        "name": mm.group(1),
        "time_date_stamp": int(mm.group(2), 16),
        "size_of_image": int(mm.group(3), 16),
        "n_sites": int(mm.group(4)),
    }
    if module["n_sites"] != len(sites):
        raise ValueError("el modulo dice %d sitios y g_sites[] tiene %d" % (module["n_sites"], len(sites)))
    for s in sites:
        if s["len"] <= 0 or s["len"] > site_max:
            raise ValueError("RVA %#x: len %d fuera de 1..%d" % (s["rva"], s["len"], site_max))
    return site_max, sites, module


def read_pe(path):
    with open(path, "rb") as f:
        d = f.read()
    if len(d) < 0x40 or d[:2] != b"MZ":
        raise ValueError("no es un PE (MZ)")
    pe = struct.unpack_from("<I", d, 0x3C)[0]
    if pe + 24 > len(d) or d[pe:pe + 4] != b"PE\0\0":
        raise ValueError("no es un PE (signatura)")
    machine, numsec, tds = struct.unpack_from("<HHI", d, pe + 4)
    opt = pe + 24
    magic = struct.unpack_from("<H", d, opt)[0]
    if magic != 0x20B:
        raise ValueError("no es x86-64 (magic PE32+ 0x20B)")
    sizeofimage = struct.unpack_from("<I", d, opt + 56)[0]
    optsz = struct.unpack_from("<H", d, pe + 20)[0]
    secs = []
    off = opt + optsz
    for i in range(numsec):
        e = off + i * 40
        name = d[e:e + 8].rstrip(b"\0").decode("ascii", "replace")
        vsize, va, rsize, rptr = struct.unpack_from("<IIII", d, e + 8)
        secs.append((name, va, max(vsize, rsize), rptr, rsize))
    return d, tds, sizeofimage, secs


def rva_to_off(secs, rva):
    for name, va, span, rptr, rsize in secs:
        if va <= rva < va + span:
            if rva - va >= rsize:
                raise ValueError("RVA %#X sin datos en disco" % rva)
            return rptr + (rva - va)
    raise ValueError("RVA fuera de secciones: 0x%X" % rva)


def fmt_ins(ins):
    return "%s %s" % (ins.mnemonic, ins.op_str) if ins.op_str else ins.mnemonic


def main():
    if len(sys.argv) != 2:
        print("uso: python port/tools/check_walk_table.py RUTA_DLL")
        return 2
    dll_path = sys.argv[1]
    if not os.path.isfile(dll_path):
        print("no existe la DLL: %s" % dll_path)
        return 2

    try:
        import capstone
    except ImportError:
        print("falta capstone para desensamblar (python -m pip install capstone)")
        return 2

    try:
        site_max, sites, mod = parse_walk_c()
    except (OSError, ValueError) as e:
        print("FALLA al leer la tabla de %s: %s" % (WALK_C, e))
        return 1

    try:
        d, tds, soi, secs = read_pe(dll_path)
    except (OSError, ValueError, struct.error) as e:
        print("no se puede leer la DLL %s: %s" % (dll_path, e))
        return 2

    md = capstone.Cs(capstone.CS_ARCH_X86, capstone.CS_MODE_64)
    fallos = []
    print("Tabla: %s  TimeDateStamp 0x%08X  SizeOfImage 0x%X  sitios %d (max %d B)" % (
        mod["name"], mod["time_date_stamp"], mod["size_of_image"], len(sites), site_max))
    print("DLL:   %s  TimeDateStamp 0x%08X  SizeOfImage 0x%X" % (dll_path, tds, soi))
    if tds != mod["time_date_stamp"]:
        fallos.append("TimeDateStamp: tabla 0x%08X != DLL 0x%08X" % (mod["time_date_stamp"], tds))
    if soi != mod["size_of_image"]:
        fallos.append("SizeOfImage: tabla 0x%X != DLL 0x%X" % (mod["size_of_image"], soi))
    print("Cabecera PE: %s" % ("OK" if not fallos else "FALLA"))

    for rva, hexa, why in FACTS:
        want = bytes.fromhex(hexa)
        try:
            o = rva_to_off(secs, rva)
        except ValueError as e:
            fallos.append("%#x: %s" % (rva, e))
            continue
        ok = d[o:o + len(want)] == want
        print("  %-5s %#-9x %s" % ("OK" if ok else "FALLA", rva, why))
        if not ok:
            fallos.append("%#x: la DLL no tiene %s (%s)" % (rva, hexa, why))

    offsets = {}
    for s in sites:
        try:
            offsets[s["rva"]] = rva_to_off(secs, s["rva"])
        except ValueError as e:
            fallos.append("%#x: %s" % (s["rva"], e))
            continue
        real = d[offsets[s["rva"]]:offsets[s["rva"]] + s["len"]]
        if real != s["ahora"]:
            fallos.append("%#x: bytes de ahora no coinciden: DLL %s != tabla %s" % (
                s["rva"], real.hex(), s["ahora"].hex()))

    # The four magnification instructions must hold the six chosen floats, and 80 must change them too.
    sites_by_rva = {s["rva"]: s for s in sites}
    print("\nMagnitudes (0.24 / magnitud = duracion de casilla):")
    for rva in sorted(MAG_SITES):
        name, now_mag, opt_mags = MAG_SITES[rva]
        s = sites_by_rva.get(rva)
        if s is None:
            fallos.append("%#x (%s): no esta en g_sites[]" % (rva, name))
            continue
        if s["len"] != 10 or s["ahora"][:6] not in (
                bytes([0xC7, 0x81, 0xA4, 0, 0, 0]), bytes([0xC7, 0x87, 0xA4, 0, 0, 0])):
            fallos.append("%#x (%s): no es la instruccion mov dword [reg+0xa4], inm32" % (rva, name))
            continue
        row = []
        for col in ("60", "80", "120"):
            nominal, chosen = opt_mags[col]
            got = struct.unpack("<f", s[col][6:10])[0]
            want = struct.unpack("<f", struct.pack("<f", chosen))[0]
            if got != want:
                fallos.append("%s/%#x (%s): magnitud %.6f != esperada %.6f" % (col, rva, name, got, want))
            margen = 1000.0 * (0.24 / nominal - 0.24 / got) if nominal else 0.0
            row.append("%s: %.6f (nominal %.1f, margen %.2f ms)" % (col, got, nominal, margen))
        print("  %#-8x %-6s ahora %.1ff | %s" % (rva, name, now_mag, " | ".join(row)))

    def decode_whole(buf, off, rva, n):
        code = bytes(buf[off:off + n])
        ins = list(md.disasm(code, rva))
        if not ins:
            return None, "no desensambla"
        total = sum(i.size for i in ins)
        if total != n:
            return None, "desensambla %d de %d bytes" % (total, n)
        return ins, None

    def boundaries_ok(buf, rva):
        off = offsets[rva]
        # Try instruction starts up to 15 bytes before the site; a start that reaches both rva and
        # rva + len as boundaries shows the change falls exactly where the next instruction starts.
        for k in range(0, 16):
            start_rva = rva - k
            start_off = off - k
            if start_off < 0:
                break
            window = bytes(buf[start_off:off + 96])
            ins = list(md.disasm(window, start_rva))
            if not ins:
                continue
            starts = set(i.address for i in ins)
            if rva in starts and rva + sites_by_rva[rva]["len"] in starts:
                return True
        return False

    sites_by_rva = {s["rva"]: s for s in sites}

    for col in OPTIONS:
        patched = bytearray(d)
        changed = []
        for s in sites:
            if s["rva"] not in offsets:
                continue
            off = offsets[s["rva"]]
            patch = s["ahora"] if col == "ahora" else s[col]
            if patch != s["ahora"]:
                changed.append(s["rva"])
            patched[off:off + s["len"]] = patch
        print("\n=== opcion %s: cambian %d sitios%s ===" % (
            col, len(changed), "" if not changed else " (" + ", ".join("%#x" % x for x in changed) + ")"))
        for s in sites:
            rva = s["rva"]
            if rva not in offsets:
                continue
            off = offsets[rva]
            patch = s["ahora"] if col == "ahora" else s[col]
            ins, err = decode_whole(patched, off, rva, s["len"])
            if err:
                fallos.append("%s/%#x: %s" % (col, rva, err))
                print("  %#-8x %-6s FALLA: %s" % (rva, col, err))
                continue
            if not boundaries_ok(patched, rva):
                fallos.append("%s/%#x: el cambio no empieza y acaba en instrucciones enteras" % (col, rva))
                print("  %#-8x %-6s FALLA: limite de instruccion" % (rva, col))
                continue
            print("  %#-8x %-6s %-4d B  %s" % (rva, col, s["len"], " ; ".join(fmt_ins(i) for i in ins)))

    if fallos:
        print("\nFALLOS:")
        for x in fallos:
            print("  - %s" % x)
        print("\nRESULTADO: FALLA")
        return 1
    print("\nRESULTADO: TODO CUADRA (cabecera, bytes de ahora, longitudes, instrucciones y seis magnitudes en ahora/60/80/120)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
