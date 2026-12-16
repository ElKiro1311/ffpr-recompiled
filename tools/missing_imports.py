#!/usr/bin/env python3
"""Imports of a game's modules that the runtime does not implement (read from runtime/src, gfx and the PE files).
usage: missing_imports.py <game dir> [<game dir>...]"""
import collections, glob, os, re, sys
import pefile
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..')
have = set()
for p in glob.glob(ROOT + '/runtime/src/*.c') + glob.glob(ROOT + '/gfx/*.cpp'):
    s = open(p, encoding='utf8', errors='replace').read()
    mac = dict(re.findall(r'#define\s+(\w+)\s+"([^"]+\.(?:dll|DLL))"', s))
    for d, n in re.findall(r'\{\s*("[^"]+"|\w+)\s*,\s*"([^"]+)"\s*,', s):
        d = d.strip('"') if d[0] == '"' else mac.get(d, '*' if d == 'NULL' else None)
        if d: have.add((d.lower().split('.')[0], n))
    for d, n in re.findall(r'\bE1\((\w+),\s*(\w+)\)', s):
        if d in mac: have.add((mac[d].lower().split('.')[0], n))
def ok(dll, n):
    d = dll.lower().split('.')[0]
    if (d, n) in have or ('*', n) in have: return True
    return d.startswith(('api-ms-win-', 'ext-ms-win-')) and ('kernel32', n) in have
miss = collections.defaultdict(lambda: collections.defaultdict(set)); tot = 0
for g in sys.argv[1:]:
    exe = [f for f in os.listdir(g) if f.lower().endswith('.exe') and os.path.isdir(os.path.join(g, f[:-4] + '_Data'))][0]
    mods = [exe, 'UnityPlayer.dll', 'GameAssembly.dll'] + glob.glob(os.path.join(g, exe[:-4] + '_Data', 'Plugins', '**', '*.dll'), recursive=True)
    names = {os.path.basename(m).lower().split('.')[0] for m in mods}
    for m in mods:
        if 'steam_api' in m: continue
        pe = pefile.PE(os.path.join(g, m), fast_load=True)
        pe.parse_data_directories([1, 13])
        for at in ('DIRECTORY_ENTRY_IMPORT', 'DIRECTORY_ENTRY_DELAY_IMPORT'):
            for e in getattr(pe, at, []):
                dll = e.dll.decode()
                if dll.lower().split('.')[0] in names: continue
                for i in e.imports:
                    tot += 1
                    # the loader names an import by ordinal "#<n>"
                    n = '#%d' % i.ordinal if i.import_by_ordinal else i.name.decode()
                    if not ok(dll, n):
                        miss[dll.lower()][n + ('=' + i.name.decode() if i.import_by_ordinal and i.name else '')].add(os.path.basename(m).split('.')[0])
n = 0
for d in sorted(miss):
    n += len(miss[d])
    print('%s (%d): %s' % (d, len(miss[d]), ', '.join('%s[%s]' % (k, '/'.join(sorted(v))) for k, v in sorted(miss[d].items()))))
print('imports %d, missing %d, registered %d' % (tot, n, len(have)))
