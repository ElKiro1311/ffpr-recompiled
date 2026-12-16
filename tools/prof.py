#!/usr/bin/env python3
"""prof.py <prof.txt> <game folder> [--names script.json] [--frames a-b] [--ms a-b] [--top n] [--tree function]

Tables from the sampling profiler (runtime/src/prof.c): time per function (self) and time in a
function with everything it calls (total). Without --frames it lists the slow stretches first.
Names of GameAssembly functions come from Il2CppDumper's script.json."""
import argparse, bisect, collections, json, os, struct, sys

ap = argparse.ArgumentParser()
ap.add_argument("prof"); ap.add_argument("game")
ap.add_argument("--names"); ap.add_argument("--frames"); ap.add_argument("--ms"); ap.add_argument("--top", type=int, default=35)
ap.add_argument("--tree", help="callers and callees of the functions whose name contains this text")
o = ap.parse_args()

def pdata(path):
    d = open(path, "rb").read()
    pe = struct.unpack_from("<I", d, 0x3c)[0]
    ns, opt = struct.unpack_from("<H", d, pe + 6)[0], struct.unpack_from("<H", d, pe + 20)[0]
    rva, size = struct.unpack_from("<II", d, pe + 24 + 112 + 24)
    for i in range(ns):
        vs, va, rs, raw = struct.unpack_from("<IIII", d, pe + 24 + opt + 40 * i + 8)
        if va <= rva < va + max(vs, rs):
            t = d[raw + rva - va: raw + rva - va + size]
            return [struct.unpack_from("<I", t, k)[0] for k in range(0, len(t) - 11, 12)]
    return []

data = next(f for f in os.listdir(o.game) if f.endswith("_Data"))
MODS = [("exe", 0x140000000, next(f for f in os.listdir(o.game) if f.endswith(".exe"))), ("Unity", 0x180000000, "UnityPlayer.dll"),
        ("Game", 0x182000000, "GameAssembly.dll"), ("Disk", 0x185000000, data + "/Plugins/x86_64/DiskUtilsWinAPI.dll"),
        ("sead", 0x186000000, data + "/Plugins/x86_64/sead.dll")]
names = {}
if o.names:
    for m in json.load(open(o.names, encoding="utf-8"))["ScriptMethod"]: names[m["Address"]] = m["Name"]
starts = {}
for n, b, p in MODS:
    s = set(pdata(os.path.join(o.game, p)))
    if n == "Game": s |= set(names)
    starts[n] = sorted(s)

cache = {}
def fn(v):
    """name of the function that contains the address v"""
    if v in cache: return cache[v]
    r = "%x" % v
    for n, b, p in reversed(MODS):
        if v >= b:
            i = bisect.bisect_right(starts[n], v - b) - 1
            a = starts[n][i] if i >= 0 else 0
            r = names.get(a) if n == "Game" and a in names else "%s!%x" % (n, b + a)
            break
    cache[v] = r
    return r

S = []
for l in open(o.prof):
    t = l.split()
    if len(t) < 3: continue
    try: S.append((int(t[0]), int(t[1].split(":")[0]), t[2], [int(x, 16) for x in t[3:]]))
    except ValueError: pass
t0 = S[0][0]
if not o.frames and not o.ms:
    # stretches of more than 250 ms without a new frame, joined when close
    runs = []; i = 0
    while i < len(S):
        j = i
        while j + 1 < len(S) and S[j + 1][1] == S[i][1]: j += 1
        if S[j][0] - S[i][0] > 120: runs.append([S[i][0] - t0, S[j][0] - t0, S[i][1]])
        i = j + 1
    joined = []
    for r in runs:
        if joined and r[0] - joined[-1][1] < 400: joined[-1][1] = r[1]; joined[-1][3] += r[1] - r[0]; joined[-1][4] = r[2]
        else: joined.append([r[0], r[1], r[2], r[1] - r[0], r[2]])
    print("%d samples, %.1f s; slow stretches (ms from the start):" % (len(S), (S[-1][0] - t0) / 1000))
    for a, b, f, s, g in joined:
        if b - a > 500: print("  %7d - %7d  %6d ms  frames %d-%d" % (a, b, b - a, f, g))
    sys.exit()
if o.frames:
    a, b = map(int, o.frames.split("-")); S = [s for s in S if a <= s[1] <= b]
if o.ms:
    a, b = map(int, o.ms.split("-")); S = [s for s in S if a <= s[0] - t0 <= b]
N = len(S)
print("%d samples, %.2f s, frames %d-%d" % (N, (S[-1][0] - S[0][0]) / 1000, S[0][1], S[-1][1]))
def top(c, title, n):
    print("\n" + title)
    for k, v in c.most_common(n): print("  %5.1f%%  %s" % (100 * v / N, k))
self_, host, total = collections.Counter(), collections.Counter(), collections.Counter()
up, down = collections.Counter(), collections.Counter()
for ms, fr, w, st in S:
    me = fn(int(w[1:].split("+")[0], 16)) if w[0] == "G" else "[" + w[1:].split("+")[0] + "]"
    self_[me] += 1
    chain = [me] + [fn(v) for v in st]
    total.update(set(chain))
    if o.tree:
        hit = [i for i, c in enumerate(chain) if o.tree in c]
        if hit:
            up.update(set(chain[hit[-1] + 1:hit[-1] + 4])); down.update(set(chain[:hit[0]]))
top(self_, "self", o.top); top(total, "total (with what it calls)", o.top * 2)
if o.tree: top(up, "callers of " + o.tree, 25); top(down, "called from " + o.tree, 40)
