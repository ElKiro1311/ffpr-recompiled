#!/usr/bin/env python3
"""List of the functions a game uses, from the caches of translated code that playing it leaves behind.

  function_list.py <GameAssembly.dll | its list> <output folder> <cache or list> [<cache or list>...]

The app translates them while the game starts (assets/functions/<name>.bin; the name is the TimeDateStamp and the
SizeOfImage of the game's GameAssembly.dll). Each entry is the address of a function, as a 32-bit offset from
0x140000000, in the order in which the game came to need them.
"""
import os
import re
import struct
import sys


def name(path):
    if re.fullmatch(r'[0-9a-f]{16}\.bin', os.path.basename(path)):
        return os.path.basename(path)[:16]
    d = open(path, 'rb').read(4096)
    pe, = struct.unpack_from('<I', d, 0x3c)
    return '%08x%08x' % (struct.unpack_from('<I', d, pe + 8)[0], struct.unpack_from('<I', d, pe + 80)[0])


def functions(path):
    d = open(path, 'rb').read()
    if re.fullmatch(r'[0-9a-f]{16}\.bin', os.path.basename(path)):      # a list that this script made
        yield from (0x140000000 + o for (o,) in struct.iter_unpack('<I', d))
        return
    k = 24
    while k + 24 <= len(d):
        magic, va, _, code, relocs = struct.unpack_from('<IQIII', d, k)
        k += 24 + relocs * 8 + code
        if magic != 0x52454331 or k > len(d):
            break
        yield va


build, out, caches = sys.argv[1], sys.argv[2], sys.argv[3:]
build = name(build)
seen = {}
for c in caches:
    n = len(seen)
    for va in functions(c):
        seen.setdefault(va)
    print(f'{os.path.basename(c)}: {len(seen) - n} new')
os.makedirs(out, exist_ok=True)
with open(os.path.join(out, build + '.bin'), 'wb') as f:
    for va in seen:
        f.write(struct.pack('<I', va - 0x140000000))
print(f'{build}: {len(seen)} functions')
