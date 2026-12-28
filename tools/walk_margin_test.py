#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Small simulation test for the six walk/run magnification values in runtime/src/walk.c.

It reads the four magnification sites from g_sites[] and checks them against the chosen floats, then
simulates 300 cells per case at 59.94, 60, 60.1 and 120 Hz with clock jitter of 0.3, 1 and 2 ms.
Criteria: with 1 ms or less, no pause and no jump and the nominal number of frames per cell at any rate
(60 at 120 Hz is a step every two frames, normal). Run with the old nominal values (0.9, 1.2, 1.8, 2.4,
3.6) the 60 Hz jitter of 1 ms leaves about 57 pauses per 100 cells and this test fails.
In option 80 the game adds the frame time rounded to 1/120 s (site 0xE89FA6), and so does this test; the
screen pixels of every frame are checked by test_walk_steps.c.
Exit 0 only if the table has the six new values and the simulation passes.
"""
import os
import random
import struct
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import check_walk_table as cwt  # noqa: E402

# Explicit six settings: option, kind, base magnitude, chosen magnitude, rounded option
SETTINGS = (
    ("60", "andar", 0.9, 0.915099, True),
    ("60", "correr", 1.8, 1.830198, True),
    ("80", "andar", 1.2, 1.201, False),
    ("80", "correr", 2.4, 2.402, False),
    ("120", "andar", 1.8, 1.830198, True),
    ("120", "correr", 3.6, 3.714212, True),
)
OLD = (
    ("60", "andar", 0.9, 0.9, True),
    ("60", "correr", 1.8, 1.8, True),
    ("80", "andar", 1.2, 1.2, False),
    ("80", "correr", 2.4, 2.4, False),
    ("120", "andar", 1.8, 1.8, True),
    ("120", "correr", 3.6, 3.6, True),
)
RVA = {"andar": (0xE91C71, 0xE91F3A), "correr": (0xE91C5B, 0xE91F22)}
HZS = (59.94, 60.0, 60.1, 120.0)
JS = (0.3, 1.0, 2.0)  # ms
CELLS = 300
SEED = 7


def f32(x):
    return struct.unpack("<f", struct.pack("<f", x))[0]


def table_values():
    """Float per (option, kind) read from g_sites[]."""
    _, sites, _ = cwt.parse_walk_c()
    by_rva = {s["rva"]: s for s in sites}
    out = {}
    for opt, kind in (("60", "andar"), ("60", "correr"), ("80", "andar"),
                      ("80", "correr"), ("120", "andar"), ("120", "correr")):
        vals = []
        for rva in RVA[kind]:
            s = by_rva.get(rva)
            if s is None or s["len"] != 10:
                raise ValueError("falta el sitio %#x en g_sites[]" % rva)
            vals.append(struct.unpack("<f", s[opt][6:10])[0])
        if vals[0] != vals[1]:
            raise ValueError("%s/%s: los dos sitios tienen %.6f y %.6f" % (opt, kind, vals[0], vals[1]))
        out[(opt, kind)] = vals[0]
    return out


def simulate(mag, rounded, base, hz, jitter_ms, stepped=False):
    """One setting on CELLS cells, like the cell loop of FieldEntity: timer += real dt; if timer >=
    moveTime, snap to the next cell; if not, position = cell + round(16*timer/moveTime) when rounded,
    or the exact float 16*timer/moveTime when not."""
    rnd = random.Random(SEED)
    t = 1.0 / hz
    j = jitter_ms / 1000.0
    base_mt = f32(0.24 / f32(base))
    mt = f32(0.24 / f32(mag))
    nominal = round(base_mt / t)
    expected = 16.0 / nominal
    k = 0
    t_prev = 0.0
    pos_prev = 0.0
    pauses = jumps = 0
    frames_total = 0
    last_steps = []
    other_steps = []
    for c in range(CELLS):
        timer = 0.0
        steps = []
        while True:
            k += 1
            now = k * t + rnd.uniform(-j, j)
            dt = f32(now - t_prev)
            t_prev = now
            if stepped:
                dt = f32(float(round(f32(dt * 120.0))) / 120.0)
            timer = f32(timer + dt)
            if timer >= mt:
                p = (c + 1) * 16.0
            else:
                q = 16.0 * timer / mt
                p = c * 16.0 + (round(q) if rounded else q)
            steps.append(p - pos_prev)
            pos_prev = p
            frames_total += 1
            if timer >= mt:
                break
        last_steps.append(steps[-1])
        other_steps.extend(steps[:-1])
        if rounded and expected < 1.0:
            zeros = sum(1 for s in steps if s == 0.0)
            pauses += max(0, zeros - nominal // 2)
            jumps += sum(1 for s in steps if s > 1.75 * max(1.0, expected))
        else:
            pauses += sum(1 for s in steps if s < 0.25 * expected)
            jumps += sum(1 for s in steps if s > 1.75 * expected)
    return {
        "par": 100.0 * pauses / CELLS,
        "sal": 100.0 * jumps / CELLS,
        "frames": frames_total / CELLS,
        "nominal": nominal,
        "last": sum(last_steps) / len(last_steps),
        "other": sum(other_steps) / len(other_steps),
    }


def main():
    fail = 0
    try:
        vals = table_values()
    except (OSError, ValueError) as e:
        print("FALLA al leer la tabla: %s" % e)
        return 1
    print("Valores en walk.c y comprobacion de la simulacion (300 casillas, semilla %d):" % SEED)
    for opt, kind, base, chosen, rounded in SETTINGS:
        got = vals[(opt, kind)]
        want = f32(chosen)
        if got != want:
            print("FALLA  %s/%s: walk.c tiene %.6f, se esperaba %.6f" % (opt, kind, got, want))
            fail += 1
        worst = 0.0
        for hz in HZS:
            for jms in JS:
                a = simulate(got, rounded, base, hz, jms, opt == "80")
                if jms <= 1.0:
                    if a["par"] != 0.0 or a["sal"] != 0.0 or abs(a["frames"] - a["nominal"]) > 1e-9:
                        print("FALLA  %s/%s hz=%.2f j=%.1fms par=%.1f sal=%.1f frames=%.2f/%d" % (
                            opt, kind, hz, jms, a["par"], a["sal"], a["frames"], a["nominal"]))
                        fail += 1
                else:
                    worst = max(worst, a["par"], a["sal"])
        print("ok     %s/%-6s mag %.6f  con j=2ms %5.1f por 100 casillas" % (opt, kind, got, worst))

    # The same test with the old nominal floats must fail: mostly the extra frame at 60 Hz with j=1 ms.
    for opt, kind, base, old_mag, rounded in OLD:
        a = simulate(f32(old_mag), rounded, base, 60.0, 1.0)
        print("Valores de antes %s/%-6s a 60 Hz j=1ms par=%.1f sal=%.1f (debe fallar)" % (
            opt, kind, a["par"], a["sal"]))
        if a["par"] <= 0.0:
            print("FALLA  la prueba con los valores de antes no detecta el paron en %s/%s" % (opt, kind))
            fail += 1
    if fail:
        print("\nRESULTADO: FALLA (%d)" % fail)
        return 1
    print("\nRESULTADO: TODO CUADRA")
    return 0


if __name__ == "__main__":
    sys.exit(main())
