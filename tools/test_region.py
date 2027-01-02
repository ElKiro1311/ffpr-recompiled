#!/usr/bin/env python3
"""The region of the game and the dates of the saves (runtime/src/dates.c).

  python -X utf8 port/tools/test_region.py                    needs a C compiler (CC, gcc on PATH or msys2)
  python -X utf8 port/tools/test_region.py <game folder>      Windows: also against the .NET of that game

Without a game it compiles, on their own:
  - the functions of k32_misc.c and win_extra.c that answer which region this is: every way of asking says en-US,
    with its numbers and its formats, whatever the language of the device; only UnityPlayer.dll hears that one;
  - dates.c against an invented il2cpp: for which devices it teaches "a. m." and "p. m.", that it only adds those
    two words, once, after the engine has started, and that it calls nothing that writes a date or a number.

With the folder of a game (the one with GameAssembly.dll; its files are only read, no window is opened) it loads
only the .NET runtime of that game in this process, runs the same dates.c on it, and compares what DateTime reads
and writes before and after, for the text that each culture of the game would write; and which save the game takes
for the newest one.
"""
import base64
import ctypes as C
import datetime
import hashlib
import os
import pathlib
import re
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parent
SRC = ROOT / "runtime" / "src"
WORK = ROOT / "build" / "test-region"

# The regions of the device that are not taught: they write the day first and "a. m.", "p. m.".
DAY_FIRST = ["es-" + r for r in "AR BO CO CR DO GT HN MX NI PE PY SV VE".split()]

failures = []


def check(ok, what):
    if not ok:
        failures.append(what)
        print("FAIL " + what)


# ---------------------------------------------------------------- the C compiler
def compiler():
    for c in (os.environ.get("CC"), shutil.which("gcc"), shutil.which("clang"), shutil.which("cc"), r"C:/msys64/ucrt64/bin/gcc.exe"):
        if c and os.path.isfile(c):
            return c
    sys.exit("FAIL no C compiler (set CC)")


def compile_c(out, sources, *flags):
    cc = compiler()
    env = dict(os.environ, TMP=str(WORK), TEMP=str(WORK), TMPDIR=str(WORK),
               PATH=os.path.dirname(cc) + os.pathsep + os.environ.get("PATH", ""))
    subprocess.run([cc, "-O1", "-Wall", "-Wno-unused-function", "-I", str(WORK), *flags, *map(str, sources), "-o", str(out)],
                   check=True, env=env)
    return out


# The part of runtime/src/w64.h that managed.h and dates.c use.
W64_H = r"""
#ifndef FAKE_W64_H
#define FAKE_W64_H
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
typedef struct CPU { int unused; } CPU;
typedef struct { int attached; void *handle; } w64_module_t;
w64_module_t *w64_module_find(const char *name);
uint64_t w64_module_export(w64_module_t *m, const char *name);
uint64_t w64_call(CPU *c, uint64_t fn, int n, ...);
uint64_t w64_thread_id(void);
void w64_log(const char *fmt, ...);
static inline uint32_t rd32(uint64_t a) { uint32_t v; memcpy(&v, (const void *)(uintptr_t)a, 4); return v; }
static inline uint64_t rd64(uint64_t a) { uint64_t v; memcpy(&v, (const void *)(uintptr_t)a, 8); return v; }
static inline void wr64(uint64_t a, uint64_t v) { memcpy((void *)(uintptr_t)a, &v, 8); }
void w64_host_path(const char *win, char *out, size_t cap);
#endif
"""

# w64_call with up to four whole or pointer arguments: what dates.c and managed.h pass.
CALL_C = r"""
uint64_t w64_call(CPU *c, uint64_t fn, int n, ...)
{
    uint64_t a[4] = { 0, 0, 0, 0 };
    va_list v;
    va_start(v, n);
    for (int i = 0; i < n && i < 4; i++) a[i] = va_arg(v, uint64_t);
    va_end(v);
    return ((uint64_t (*)(uint64_t, uint64_t, uint64_t, uint64_t))(uintptr_t)fn)(a[0], a[1], a[2], a[3]);
}
void w64_log(const char *fmt, ...)
{
    va_list v;
    va_start(v, fmt);
    printf("log ");
    vprintf(fmt, v);
    printf("\n");
    fflush(stdout);
    va_end(v);
}
"""

# An il2cpp with what dates.c asks of it: the table of words of DateTimeFormatInfo and a few methods.
FAKE_C = r"""
#include "w64.h"
#include <stdlib.h>
int w64_dates_teach(const char *lang);
void w64_dates_poll(CPU *c);
typedef struct { const char *text; long long time; } fake_entry;
int w64_dates_fix(const char *text, long long file_time, const fake_entry *folder, int n, char *out, size_t cap);
""" + CALL_C + r"""
typedef uint64_t u;
#define F(n) static u n(u a, u b, u c, u d)
typedef struct { u head[2]; int32_t len; uint16_t text[512]; } str_t;
typedef struct { u head[2]; u text; int32_t kind, value; } word_t;
static struct { u head[3]; u len; u item[16]; } table;
static int gc, frame, first = -1, stranger;
static u thread = 1;
static char calls[512];
static int tag_mgr, tag_slot, tag_list;
static u fake_mgr, fake_list, fake_slots[4], orig_ts[4], barrier_ts[4];
static int barriers;
static const char *fake_save_dir;
static int nfake;
void w64_host_path(const char *win, char *out, size_t cap) { snprintf(out, cap, "%s", win); }

static u str(const char *s)
{
    str_t *x = calloc(1, sizeof *x);
    for (; s[x->len]; x->len++) x->text[x->len] = (unsigned char)s[x->len];
    return (u)(uintptr_t)x;
}
static void text_of(u s, char *to)
{
    str_t *x = (void *)(uintptr_t)s;
    int i = 0;
    for (; i < x->len; i++) to[i] = (char)x->text[i];
    to[i] = 0;
}
static void add(const char *s, int kind, int value)
{
    for (int i = 0; i < 16; i++) {
        if (table.item[i]) continue;
        word_t *w = calloc(1, sizeof *w);
        w->text = str(s); w->kind = kind; w->value = value;
        table.item[i] = (u)(uintptr_t)w;
        return;
    }
}
static int known(const char *end)
{
    char t[64];
    for (int i = 0; i < 16; i++) {
        if (!table.item[i]) continue;
        text_of(((word_t *)(uintptr_t)table.item[i])->text, t);
        if (strlen(t) <= strlen(end) && !strcmp(end + strlen(end) - strlen(t), t)) return 1;
    }
    return 0;
}

F(f_domain_get) { if (first < 0) first = frame; return 1; }
F(f_domain_assembly_open) { return 2; }
F(f_assembly_get_image) { return 3; }
F(f_class_from_name)
{
    const char *n = (const char *)(uintptr_t)c;
    if (!strcmp(n, "SaveSlotManager")) return getenv("FAKE_SLOTS") ? (u)(uintptr_t)&tag_mgr : 0;
    if (!strcmp(n, "SaveSlotData")) return getenv("FAKE_SLOTS") ? (u)(uintptr_t)&tag_slot : 0;
    return (u)(uintptr_t)strdup(n);
}
F(f_class_get_method_from_name)
{
    const char *hide = getenv("FAKE_BREAK");
    if (hide && !strcmp(hide, (const char *)(uintptr_t)b)) return 0;
    return (u)(uintptr_t)strdup((const char *)(uintptr_t)b);
}
F(f_runtime_invoke)
{
    const char *m = (const char *)(uintptr_t)a;
    void **args = (void **)(uintptr_t)c;
    static u box[3];
    char t[64];
    strcat(calls, " "); strcat(calls, m);
    if (!strcmp(m, "get_CurrentInfo")) return 100;
    if (!strcmp(m, "CreateTokenHashTable")) return (u)(uintptr_t)&table;
    if (!strcmp(m, "InsertHash")) { text_of((u)(uintptr_t)args[1], t); add(t, *(int32_t *)args[2], *(int32_t *)args[3]); return 0; }
    if (!strcmp(m, "TryParse")) { text_of((u)(uintptr_t)args[0], t); box[2] = (u)known(t); return (u)(uintptr_t)box; }
    if (!strcmp(m, "Instance")) return fake_mgr;
    if (!strcmp(m, "GetSavePath")) return str(fake_save_dir ? fake_save_dir : ".");
    if (!strcmp(m, "get_SaveSlotDataList")) return fake_list;
    if (!strcmp(m, "get_AutoSlot") || !strcmp(m, "get_SuspendedSlot")) return 0;
    stranger = 1;
    return 0;
}
F(f_array_length) { return 16; }
F(f_string_new) { return str((const char *)(uintptr_t)a); }
F(f_string_length) { return (u)((str_t *)(uintptr_t)a)->len; }
F(f_string_chars) { return (u)(uintptr_t)((str_t *)(uintptr_t)a)->text; }
F(f_object_get_class) { u *o = (u *)(uintptr_t)a; return o && o[0] ? o[0] : 4; }
F(f_class_get_field_from_name) { return (u)(uintptr_t)strdup((const char *)(uintptr_t)b); }
F(f_field_get_offset)
{
    const char *n = (const char *)(uintptr_t)a;
    if (!strcmp(n, "tokenString")) return 16;
    if (!strcmp(n, "tokenType")) return 24;
    if (!strcmp(n, "tokenValue")) return 28;
    if (!strcmp(n, "timeStamp")) return 0x60;
    if (!strcmp(n, "id")) return 0x30;
    if (!strcmp(n, "<SaveSlotDataList>k__BackingField")) return 0x48;
    if (!strcmp(n, "<AutoSlot>k__BackingField")) return 0x50;
    if (!strcmp(n, "<SuspendedSlot>k__BackingField")) return 0x58;
    if (!strcmp(n, "_items")) return 16;
    if (!strcmp(n, "_size")) return 24;
    return 0;
}
F(f_gc_disable) { gc++; return 0; }
F(f_gc_enable) { gc--; return 0; }
F(f_gc_wbarrier_set_field)
{
    if (a && b) {
        *(u *)(uintptr_t)b = c;
        barriers++;
        for (int i = 0; i < 4; i++)
            if (fake_slots[i] && b == fake_slots[i] + 0x60) barrier_ts[i] = c;
    }
    return 0;
}

static w64_module_t game = { 1, 0 };
w64_module_t *w64_module_find(const char *name) { return strcmp(name, "GameAssembly.dll") ? 0 : &game; }
uint64_t w64_module_export(w64_module_t *m, const char *name)
{
#define E(n) if (!strcmp(name, "il2cpp_" #n)) return (u)(uintptr_t)f_##n;
    E(domain_get) E(domain_assembly_open) E(assembly_get_image) E(class_from_name) E(class_get_method_from_name)
    E(runtime_invoke) E(array_length) E(string_new) E(string_length) E(string_chars) E(object_get_class)
    E(class_get_field_from_name) E(field_get_offset) E(gc_disable) E(gc_enable) E(gc_wbarrier_set_field)
    return 0;
}
uint64_t w64_thread_id(void) { return thread; }

static u make_slot(int id, const char *ts)
{
    unsigned char *o = calloc(1, 128);
    *(u *)o = (u)(uintptr_t)&tag_slot;
    *(int32_t *)(o + 0x30) = id;
    *(u *)(o + 0x60) = id ? str(ts) : 0;
    return (u)(uintptr_t)o;
}
static u make_list(u *objs, int n)
{
    unsigned char *l = calloc(1, 32);
    unsigned char *a = calloc(1, 32 + 8 * 4);
    *(u *)l = (u)(uintptr_t)&tag_list;
    for (int i = 0; i < n && i < 4; i++) *(u *)(a + 32 + 8 * i) = objs[i];
    *(u *)(l + 16) = (u)(uintptr_t)a;
    *(int32_t *)(l + 24) = n;
    return (u)(uintptr_t)l;
}

int main(int argc, char **argv)
{
    CPU cpu = { 0 };
    if (!strcmp(argv[1], "teach")) {
        for (int i = 2; i < argc; i++) printf("%d\n", w64_dates_teach(strcmp(argv[i], "(null)") ? argv[i] : NULL));
        return 0;
    }
    if (!strcmp(argv[1], "fix")) {
        char line[1200];
        while (fgets(line, sizeof line, stdin)) {
            size_t l = strlen(line);
            while (l && (line[l - 1] == '\n' || line[l - 1] == '\r')) line[--l] = 0;
            char *field[24]; int nf = 0; char *p = line;
            while (nf < 24) {
                field[nf++] = p;
                char *q = strchr(p, '|');
                if (!q) break;
                *q = 0; p = q + 1;
            }
            char in[128]; long long ft = 0;
            snprintf(in, sizeof in, "%s", field[0]);
            if (nf > 1) ft = atoll(field[1]);
            fake_entry sib[16]; int ns = 0;
            for (int i = 2; i < nf && ns < 16; i++) {
                char *at = strchr(field[i], '@');
                if (!at) continue;
                *at = 0;
                sib[ns].text = field[i]; sib[ns].time = atoll(at + 1); ns++;
            }
            char out[128];
            int ok = w64_dates_fix(in, ft, sib, ns, out, sizeof out);
            printf("%d|%s\n", ok ? 1 : 0, ok ? out : in);
        }
        return 0;
    }
    table.len = 16;
    add("am", 1027, 0); add("AM", 1027, 0); add("PM", 1284, 1); add("/", 6, 0);
    fake_save_dir = getenv("FAKE_SAVE_DIR");
    if (getenv("FAKE_SLOTS") && strcmp(getenv("FAKE_SLOTS"), "2")) {
        fake_mgr = (u)(uintptr_t)calloc(1, 128);
        *(u *)(uintptr_t)fake_mgr = (u)(uintptr_t)&tag_mgr;
        fake_slots[0] = make_slot(1, "23/11/2023 07:38:23 a. m.");
        fake_slots[1] = make_slot(2, "04/09/2024 05:10:11 p. m.");
        fake_slots[2] = make_slot(3, "04/09/2025 05:10:11 p. m.");
        fake_slots[3] = make_slot(4, "12/28/2026 3:07:05 PM");
        nfake = 4;
        for (int i = 0; i < 4; i++) orig_ts[i] = *(u *)(uintptr_t)(fake_slots[i] + 0x60);
        fake_list = make_list(fake_slots, nfake);
        *(u *)((uintptr_t)fake_mgr + 0x48) = fake_list;
    }
    int progressive = getenv("FAKE_SLOTS") && !strcmp(getenv("FAKE_SLOTS"), "2");
    if (progressive) {
        fake_mgr = (u)(uintptr_t)calloc(1, 128);
        *(u *)(uintptr_t)fake_mgr = (u)(uintptr_t)&tag_mgr;
        fake_slots[0] = make_slot(1, "05/08/2024 03:15:20 p. m.");
        fake_slots[1] = make_slot(2, "22/10/2024 07:10:00 a. m.");
        fake_slots[2] = make_slot(3, "10/3/2024 4:20:00 a. m.");
        fake_slots[3] = make_slot(4, "2/19/2025 8:00:00 a. m.");
        for (int i = 0; i < 4; i++) orig_ts[i] = *(u *)(uintptr_t)(fake_slots[i] + 0x60);
    }
    for (frame = 0; frame < atoi(argv[2]); frame++) {
        if (progressive) {
            int want_n = frame < 301 ? 1 : frame < 302 ? 2 : frame < 303 ? 3 : 4;
            if (want_n != nfake) {
                nfake = want_n;
                fake_list = make_list(fake_slots, nfake);
                *(u *)((uintptr_t)fake_mgr + 0x48) = fake_list;
            }
        }
        thread = getenv("FAKE_THREADS") && frame % 2 ? 2 : 1;
        w64_dates_poll(&cpu);
    }
    for (int i = 0; i < 16; i++) {
        if (!table.item[i]) continue;
        word_t *w = (void *)(uintptr_t)table.item[i];
        char t[64];
        text_of(w->text, t);
        printf("word|%s|%d|%d\n", t, w->kind, w->value);
    }
    int unbarriered = 0;
    for (int i = 0; i < nfake; i++) {
        unsigned char *o = (unsigned char *)(uintptr_t)fake_slots[i];
        u cur = *(u *)(o + 0x60);
        if (cur != orig_ts[i] && cur != barrier_ts[i]) unbarriered++;
        char t[128];
        text_of(cur, t);
        printf("slot|%d|%s\n", *(int32_t *)(o + 0x30), t);
    }
    printf("calls%s\nfirst %d\ngc %d\nstranger %d\nbarriers %d\nunbarriered %d\n", calls, first, gc, stranger, barriers, unbarriered);
    return 0;
}
"""

# The real runtime of the game: w64.h over the loaded GameAssembly.dll.
GLUE_C = r"""
#include <windows.h>
#include "w64.h"
""" + CALL_C + r"""
w64_module_t *w64_module_find(const char *name)
{
    static w64_module_t m;
    m.handle = GetModuleHandleA(name);
    m.attached = m.handle != 0;
    return m.handle ? &m : 0;
}
uint64_t w64_module_export(w64_module_t *m, const char *name) { return (uint64_t)(uintptr_t)GetProcAddress(m->handle, name); }
uint64_t w64_thread_id(void) { return GetCurrentThreadId(); }
void w64_host_path(const char *win, char *out, size_t cap) { snprintf(out, cap, "%s", win); }
void w64_dates_poll(CPU *c);
typedef struct { const char *text; long long time; } w64_date_entry;
int w64_dates_fix(const char *text, long long file_time, const w64_date_entry *folder, int n, char *out, size_t cap);
__declspec(dllexport) void poll_frames(int n) { CPU c = { 0 }; while (n--) w64_dates_poll(&c); }
__declspec(dllexport) int fix_one(const char *in, long long t, char *out, int cap)
{
    return w64_dates_fix(in, t, 0, 0, out, (size_t)cap);
}
"""


def prepare(work):
    """A clean folder for what is compiled, with the sources in it."""
    global WORK
    WORK = work
    shutil.rmtree(WORK, ignore_errors=True)
    WORK.mkdir(parents=True, exist_ok=True)
    (WORK / "w64.h").write_text(W64_H, encoding="utf-8")
    for f in ("dates.c", "managed.h"):                    # beside the invented w64.h, so that they see that one
        if not (SRC / f).is_file():
            sys.exit("FAIL runtime/src/%s is not there" % f)
        shutil.copy(SRC / f, WORK / f)
    (WORK / "fake.c").write_text(FAKE_C, encoding="utf-8")
    (WORK / "glue.c").write_text(GLUE_C, encoding="utf-8")


# ---------------------------------------------------------------- the region the runtime says
def piece(path, start):
    """The function or the line of a source file that begins with `start`."""
    s = (SRC / path).read_text(encoding="utf-8")
    at = s.index(start)
    line = s[at:s.index("\n", at)]
    return line + "\n" if line.rstrip().endswith("}") else s[at:s.index("\n}\n", at) + 3]


def region_of_the_runtime():
    body = "".join(piece(f, s) for f, s in (
        ("k32_misc.c", "static const char *locale_str(uint32_t type)"),
        ("k32_misc.c", "static void GetUserDefaultLCID_(CPU *c)"),
        ("win_extra.c", "static void GetUserDefaultLocaleName_(CPU *c)"),
        ("win_extra.c", "static void GetThreadLocale_(CPU *c)")))
    main = r"""
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
typedef struct { uint64_t rsp, arg[4], ret; } CPU;
typedef struct { int unity; } w64_module_t;
static w64_module_t mods[2] = { { 0 }, { 1 } };
static w64_module_t *w64_module_by_va(uint64_t va) { return &mods[va == 1]; }
static w64_module_t *w64_module_find(const char *n) { return strcmp(n, "UnityPlayer.dll") ? 0 : &mods[1]; }
static uint64_t rd64(uint64_t a) { return *(uint64_t *)(uintptr_t)a; }
static int utf8_to_w16(const char *s, uint16_t *to, int cap) { int i = 0; for (; s[i] && i < cap - 1; i++) to[i] = (unsigned char)s[i]; if (cap) to[i] = 0; return i + 1; }
#define RET(v) do { c->ret = (uint64_t)(v); return; } while (0)
#define AP(i) ((void *)(uintptr_t)c->arg[i])
#define AI(i) ((int32_t)c->arg[i])
""" + body + r"""
int main(void)
{
    static const int types[] = { 0x01, 0x0E, 0x0F, 0x10, 0x16, 0x17, 0x1D, 0x1E, 0x1F, 0x28, 0x29, 0x5C };
    for (size_t i = 0; i < sizeof types / sizeof *types; i++) printf("info|%d|%s\n", types[i], locale_str((uint32_t)types[i]));
    CPU c = { 0 };
    GetThreadLocale_(&c); printf("thread|%llu\n", (unsigned long long)c.ret);
    GetUserDefaultLCID_(&c); printf("lcid|%llu\n", (unsigned long long)c.ret);
    for (uint64_t caller = 0; caller < 2; caller++) {
        uint16_t name[32];
        CPU n = { (uint64_t)(uintptr_t)&caller, { (uint64_t)(uintptr_t)name, 32 } };
        GetUserDefaultLocaleName_(&n);
        printf("name%d|", (int)caller);
        for (int i = 0; name[i]; i++) putchar(name[i]);
        putchar('\n');
    }
    return 0;
}
"""
    (WORK / "region.c").write_text(main, encoding="utf-8")
    exe = compile_c(WORK / ("region.exe" if os.name == "nt" else "region"), [WORK / "region.c"])
    same = {"info|1": "0409", "info|14": ".", "info|15": ",", "info|16": "3;0", "info|22": ".", "info|23": ",",
            "info|29": "/", "info|30": ":", "info|31": "M/d/yyyy", "info|40": "AM", "info|41": "PM",
            "info|92": "en-US", "thread": "1033", "lcid": "1033", "name0": "en-US"}
    for lang in ("en-US", "es-US", "es-MX", "es-ES", "es-AR", "fr-FR", "de-DE", "ja-JP", None):
        env = {k: v for k, v in os.environ.items() if k != "W64_LANG"}
        if lang:
            env["W64_LANG"] = lang
        got = dict(line.rsplit("|", 1) for line in subprocess.run([str(exe)], env=env, capture_output=True, text=True,
                                                                  check=True).stdout.splitlines())
        for k, v in same.items():
            check(got.get(k) == v, "device %s: %s is %r, not %r" % (lang, k, got.get(k), v))
        check(got.get("name1") == (lang or "en-US"), "device %s: UnityPlayer.dll hears %r" % (lang, got.get("name1")))


# ---------------------------------------------------------------- dates.c on the invented il2cpp
def words_of_dates_c():
    exe = compile_c(WORK / ("dates.exe" if os.name == "nt" else "dates"), [WORK / "fake.c", WORK / "dates.c"])

    cases = {"(null)": 1, "": 1, "es": 1, "en-US": 1, "en-GB": 1, "es-US": 1, "es-PR": 1, "es-PA": 1, "es-ES": 1,
             "es-CL": 1, "es-EC": 1, "et-EE": 1, "eu-ES": 1, "fr-FR": 1, "ja-JP": 1, "zh-Hant-TW": 1, "es-": 1,
             "es-M": 1, "es-MXX": 1, "es_MX": 0, "es-Latn-MX": 0, "es-Latn-US": 1, "es-419": 0, "es-MX-x-a": 0}
    cases.update({r: 0 for r in DAY_FIRST})
    out = subprocess.run([str(exe), "teach", *cases], capture_output=True, text=True, check=True).stdout.split()
    for (lang, want), got in zip(cases.items(), out):
        check(int(got) == want, "w64_dates_teach(%r) = %s, not %d" % (lang, got, want))

    def poll(lang, frames=1000, **more):
        env = {k: v for k, v in os.environ.items() if k not in ("W64_LANG", "FAKE_BREAK", "FAKE_THREADS")}
        env.update(more, **({"W64_LANG": lang} if lang else {}))
        lines = subprocess.run([str(exe), "poll", str(frames)], env=env, capture_output=True, text=True,
                               check=True).stdout.splitlines()
        return {"words": [tuple(x.split("|")[1:]) for x in lines if x.startswith("word|")],
                "calls": next(x for x in lines if x.startswith("calls")).split()[1:],
                "log": [x for x in lines if x.startswith("log ")],
                **{k: int(x.split()[1]) for k in ("first", "gc", "stranger") for x in lines if x.startswith(k + " ")}}

    before = [("am", "1027", "0"), ("AM", "1027", "0"), ("PM", "1284", "1"), ("/", "6", "0")]
    taught = before + [("a. m.", "1027", "0"), ("p. m.", "1284", "1")]
    for lang in ("en-US", "es-US", "es-ES", None):
        r = poll(lang)
        check(r["words"] == taught, "device %s: words %r" % (lang, r["words"]))
        check(r["calls"] == ["get_CurrentInfo", "CreateTokenHashTable", "InsertHash", "InsertHash", "TryParse"],
              "device %s: it calls %r (once each, and nothing that writes)" % (lang, r["calls"]))
        check(r["gc"] == 0 and not r["stranger"], "device %s: the collector stays off or an unknown call" % lang)
        check(len(r["log"]) == 1 and "are read" in r["log"][0], "device %s: log %r" % (lang, r["log"]))
    check(poll("es-US", 300)["calls"] == [], "it calls the game before the engine has had 300 frames")
    check(poll("es-US", 301)["words"] == taught, "not taught at frame 301")
    check(poll("es-US", 700, FAKE_THREADS="1")["words"] == taught, "not taught when another thread also looks for messages")
    for lang in ("es-MX", "es-AR"):
        r = poll(lang)
        check(r["words"] == before and r["calls"] == [], "device %s: the game words are touched" % lang)
    for missing in ("get_CurrentInfo", "CreateTokenHashTable", "InsertHash", "TryParse"):
        r = poll("en-US", FAKE_BREAK=missing)
        check(len(r["log"]) == 1 and "not taught" in r["log"][0] and r["gc"] == 0,
              "a game without %s: log %r" % (missing, r["log"]))

    check("w64_dates_poll(c);" in piece("user32.c", "static void PeekMessageW_(CPU *c)"),
          "PeekMessageW_ (user32.c) does not call w64_dates_poll")


def dates_of_saves():
    """dates.c on invented save dates of the shapes that failed, and on the slots the game keeps in memory."""
    exe = compile_c(WORK / ("dates.exe" if os.name == "nt" else "dates"), [WORK / "fake.c", WORK / "dates.c"])

    def at(y, mo, d, h, mi, s):
        return int(datetime.datetime(y, mo, d, h, mi, s).timestamp())

    # (the text in the save, the date of its file, its folder's other saves; the answer: 1|text or 0|text)
    cases = [
        # day first, the day over 12: en-US does not read it at all today
        ("23/11/2023 07:38:23 a. m.", 0, [], "1|11/23/2023 7:38:23 AM"),
        ("31/01/2025 12:05:09 p. m.", 0, [], "1|1/31/2025 12:05:09 PM"),
        ("18/03/2024 12:00:00 a. m.", 0, [], "1|3/18/2024 12:00:00 AM"),
        ("19/07/2024 12:00:00 p. m.", 0, [], "1|7/19/2024 12:00:00 PM"),
        # month first, as the app writes it (AM/PM: only touched if a > 12)
        ("12/28/2026 3:07:05 PM", 0, [], "0|12/28/2026 3:07:05 PM"),
        ("6/12/2024 1:00:00 PM", at(2025, 6, 15, 10, 20, 30), [("23/11/2023 1:00:00 p. m.", 0)], "0|6/12/2024 1:00:00 PM"),
        ("6/12/2024 1:00:00 PM", at(2025, 6, 15, 10, 20, 30), [], "0|6/12/2024 1:00:00 PM"),
        ("6/20/2024 1:00:00 PM", at(2025, 6, 15, 10, 20, 30), [], "0|6/20/2024 1:00:00 PM"),
        ("23/11/2023 7:38:23 AM", 0, [], "1|11/23/2023 7:38:23 AM"),
        ("2/16/2024 6:14:44 p. m.", 0, [], "1|2/16/2024 6:14:44 PM"),
        # a == b: order does not matter, never guess or replace with the file's date
        ("06/06/2024 01:00:00 p. m.", at(2025, 6, 15, 10, 20, 30), [], "1|6/6/2024 1:00:00 PM"),
        ("6/6/2024 1:00:00 PM", at(2025, 6, 15, 10, 20, 30), [], "0|6/6/2024 1:00:00 PM"),
        # doubtful (both numbers of 12 or less): the file's date says which way
        ("04/09/2024 05:10:11 p. m.", at(2024, 9, 4, 17, 10, 11), [], "1|9/4/2024 5:10:11 PM"),
        ("04/09/2024 05:10:11 p. m.", at(2024, 4, 9, 17, 10, 11), [], "1|4/9/2024 5:10:11 PM"),
        ("02/03/2025 06:04:05 a. m.", at(2025, 3, 2, 6, 4, 5), [], "1|3/2/2025 6:04:05 AM"),
        # no file date: the other saves of the folder decide (AM/PM neighbours do not vote)
        ("02/03/2025 06:04:05 a. m.", 0, [("23/11/2023 1:00:00 p. m.", 0)], "1|3/2/2025 6:04:05 AM"),
        ("02/03/2025 06:04:05 a. m.", 0, [("23/11/2023 1:00:00 PM", 0)], "0|02/03/2025 06:04:05 a. m."),
        ("02/03/2025 06:04:05 a. m.", 0, [("04/09/2024 1:00:00 PM", at(2024, 4, 9, 13, 0, 0))], "0|02/03/2025 06:04:05 a. m."),
        ("23/11/2023 1:00:00 p. m.", 0, [("02/03/2025 06:04:05 a. m.", 0)], "1|11/23/2023 1:00:00 PM"),
        # nothing can tell: the date of the file
        ("02/03/2025 06:04:05 a. m.", at(2025, 6, 15, 10, 20, 30), [], "1|6/15/2025 10:20:30 AM"),
        # nothing can tell and no file date: it stays
        ("02/03/2025 06:04:05 a. m.", 0, [], "0|02/03/2025 06:04:05 a. m."),
        # mixed PC formats (zero-padded day-first vs unpadded month-first) with copied file dates
        ("05/08/2024 03:15:20 p. m.", at(2026, 12, 18, 8, 20, 0),
         [("22/10/2024 07:10:00 a. m.", at(2026, 12, 18, 8, 20, 0)),
          ("2/19/2025 8:00:00 a. m.", at(2026, 12, 18, 8, 20, 0)),
          ("1/25/2025 9:00:00 p. m.", at(2026, 12, 18, 8, 20, 0))],
         "1|8/5/2024 3:15:20 PM"),
        ("10/3/2024 4:20:00 a. m.", at(2026, 12, 18, 8, 20, 0),
         [("22/10/2024 07:10:00 a. m.", at(2026, 12, 18, 8, 20, 0)),
          ("23/10/2024 08:10:00 a. m.", at(2026, 12, 18, 8, 20, 0)),
          ("2/19/2025 8:00:00 a. m.", at(2026, 12, 18, 8, 20, 0))],
         "1|10/3/2024 4:20:00 AM"),
        # impossible or unknown
        ("32/13/2024 1:00:00 AM", 0, [], "0|32/13/2024 1:00:00 AM"),
        ("2/3/2025 13:04:05 PM", 0, [], "0|2/3/2025 13:04:05 PM"),
        ("not a date", 0, [], "0|not a date"),
    ]
    lines = []
    for text, t, sibs, _ in cases:
        fields = [text, str(t)] + ["%s@%d" % (st, sm) for st, sm in sibs]
        lines.append("|".join(fields))
    got = subprocess.run([str(exe), "fix"], input="\n".join(lines) + "\n", capture_output=True, text=True,
                         check=True).stdout.splitlines()
    for (text, _, _, want), got_line in zip(cases, got):
        check(got_line == want, "save date %r: %r, not %r" % (text, got_line, want))

    # The game's slots in memory: its own file (named as the base64 of the SHA-256 of slotN.sav) gives the date.
    folder = WORK / "fake-saves"
    folder.mkdir(parents=True, exist_ok=True)
    slots = [
        (1, "23/11/2023 07:38:23 a. m.", datetime.datetime(2023, 11, 23, 7, 38, 23), "11/23/2023 7:38:23 AM"),
        (2, "04/09/2024 05:10:11 p. m.", datetime.datetime(2024, 9, 4, 17, 10, 11), "9/4/2024 5:10:11 PM"),
        (3, "04/09/2025 05:10:11 p. m.", datetime.datetime(2025, 4, 9, 17, 10, 11), "4/9/2025 5:10:11 PM"),
        (4, "12/28/2026 3:07:05 PM", None, "12/28/2026 3:07:05 PM"),
    ]
    for number, _, when, _ in slots:
        if when is None:
            continue
        name = base64.b64encode(hashlib.sha256(("slot%d.sav" % number).encode()).digest()).decode().replace("/", "=")
        p = folder / name
        p.write_bytes(b"")
        t = when.timestamp()
        os.utime(p, (t, t))
    for lang in ("en-US", "es-MX"):
        env = {k: v for k, v in os.environ.items() if k not in ("W64_LANG", "FAKE_BREAK", "FAKE_THREADS", "FAKE_SLOTS", "FAKE_SAVE_DIR")}
        env.update(W64_LANG=lang, FAKE_SLOTS="1", FAKE_SAVE_DIR=str(folder))
        lines = subprocess.run([str(exe), "poll", "650"], env=env, capture_output=True, text=True, check=True).stdout.splitlines()
        got = {}
        words = []
        meta = {}
        for line in lines:
            if line.startswith("slot|"):
                _, number, text = line.split("|", 2)
                got[int(number)] = text
            elif line.startswith("word|"):
                words.append(tuple(line.split("|")[1:]))
            elif line.startswith(("barriers ", "unbarriered ")):
                k, v = line.split()
                meta[k] = int(v)
        for number, _, _, want in slots:
            check(got.get(number) == want, "device %s slot %d after the game loaded: %r, not %r" % (lang, number, got.get(number), want))
        check(meta.get("barriers") == 3, "device %s: gc write barrier called %r times, not 3" % (lang, meta.get("barriers")))
        check(meta.get("unbarriered") == 0, "device %s: %r slot field(s) written without gc write barrier" % (lang, meta.get("unbarriered")))
        logs = [x for x in lines if x.startswith("log ")]
        check(any("save dates fixed: 3" in x for x in logs), "device %s: the slots fixed are not logged: %r" % (lang, logs))
        check(any("[dates] check: 4 ok, 0 changed" in x for x in logs), "device %s: post-fix check log missing: %r" % (lang, logs))
        for x in logs:
            if "[dates] slot " in x:
                m = re.search(r"\[dates\] slot (-?\d+):", x)
                check(m is not None and 1 <= int(m.group(1)) <= 4, "device %s: bad slot id in log: %r" % (lang, x))
        calls = next(x for x in lines if x.startswith("calls"))
        if lang == "en-US":
            check("calls get_CurrentInfo CreateTokenHashTable InsertHash InsertHash TryParse Instance" in calls,
                  "the slots are looked at only after teaching")
        else:
            before = [("am", "1027", "0"), ("AM", "1027", "0"), ("PM", "1284", "1"), ("/", "6", "0")]
            check(words == before, "device %s: words were modified: %r" % (lang, words))
            check("InsertHash" not in calls and "get_CurrentInfo" not in calls and "TryParse" not in calls,
                  "device %s: teaching was called: %s" % (lang, calls))

    # Progressive slot loading with copied file dates: already-fixed slots still vote with their original text,
    # and slots decided by fallback or cross-style votes are re-evaluated as more saves arrive.
    copied = WORK / "fake-saves-copied"
    copied.mkdir(parents=True, exist_ok=True)
    copy_ts = datetime.datetime(2026, 12, 18, 8, 20, 0).timestamp()
    for number in (1, 2, 3, 4):
        name = base64.b64encode(hashlib.sha256(("slot%d.sav" % number).encode()).digest()).decode().replace("/", "=")
        p = copied / name
        p.write_bytes(b"")
        os.utime(p, (copy_ts, copy_ts))
    env = {k: v for k, v in os.environ.items() if k not in ("W64_LANG", "FAKE_BREAK", "FAKE_THREADS", "FAKE_SLOTS", "FAKE_SAVE_DIR")}
    env.update(W64_LANG="en-US", FAKE_SLOTS="2", FAKE_SAVE_DIR=str(copied))
    lines = subprocess.run([str(exe), "poll", "340"], env=env, capture_output=True, text=True, check=True).stdout.splitlines()
    got = {}
    meta = {}
    for line in lines:
        if line.startswith("slot|"):
            _, number, text = line.split("|", 2)
            got[int(number)] = text
        elif line.startswith(("barriers ", "unbarriered ")):
            k, v = line.split()
            meta[k] = int(v)
    check(meta.get("unbarriered") == 0 and meta.get("barriers", 0) >= 4,
          "progressive slots: barriers=%r, unbarriered=%r" % (meta.get("barriers"), meta.get("unbarriered")))
    for number, want in ((1, "8/5/2024 3:15:20 PM"), (2, "10/22/2024 7:10:00 AM"),
                         (3, "10/3/2024 4:20:00 AM"), (4, "2/19/2025 8:00:00 AM")):
        check(got.get(number) == want, "progressive slot %d with copied mtime: %r, not %r" % (number, got.get(number), want))


# ---------------------------------------------------------------- the real .NET of a game
P = C.c_void_p


class Game:
    """The IL2CPP runtime of one game, alone in this process: System.DateTime, CultureInfo and the saves."""

    def __init__(self, folder, lcid=0x0409):
        """lcid: the region that the game finds as its own (it asks with GetThreadLocale, as on a device)."""
        if not C.windll.kernel32.SetThreadLocale(lcid):
            raise OSError("SetThreadLocale(%#x)" % lcid)
        self.d = C.WinDLL(os.path.join(folder, "GameAssembly.dll"))
        for name, res, *args in (
                ("set_data_dir", None, C.c_char_p), ("init", C.c_int, C.c_char_p), ("gc_disable", None),
                ("domain_get", P), ("domain_assembly_open", P, P, C.c_char_p), ("assembly_get_image", P, P),
                ("class_from_name", P, P, C.c_char_p, C.c_char_p), ("class_get_methods", P, P, C.POINTER(P)),
                ("class_get_parent", P, P), ("class_get_name", C.c_char_p, P), ("class_from_type", P, P),
                ("class_get_field_from_name", P, P, C.c_char_p), ("field_get_offset", C.c_size_t, P),
                ("field_get_type", P, P), ("method_get_name", C.c_char_p, P), ("method_get_param_count", C.c_uint32, P),
                ("method_get_param", P, P, C.c_uint32), ("type_get_name", C.c_void_p, P), ("object_new", P, P),
                ("object_get_class", P, P), ("object_unbox", P, P), ("value_box", P, P, P),
                ("runtime_invoke", P, P, P, C.POINTER(P), C.POINTER(P)), ("string_new", P, C.c_char_p),
                ("string_chars", P, P), ("string_length", C.c_int, P), ("array_length", C.c_uint32, P)):
            f = getattr(self.d, "il2cpp_" + name)
            f.restype, f.argtypes = res, args
        data = next(pathlib.Path(folder).glob("*_Data/il2cpp_data"))
        self.d.il2cpp_set_data_dir(str(data).encode("mbcs"))
        if not self.d.il2cpp_init(b"test_region"):
            raise RuntimeError("il2cpp_init")
        self.d.il2cpp_gc_disable()                   # what Python holds has no root
        self.DateTime = self.klass("mscorlib", "System", "DateTime")
        self.Culture = self.klass("mscorlib", "System.Globalization", "CultureInfo")
        self.cultures = {}

    def klass(self, assembly, ns, name):
        a = self.d.il2cpp_domain_assembly_open(self.d.il2cpp_domain_get(), assembly.encode())
        return self.d.il2cpp_class_from_name(self.d.il2cpp_assembly_get_image(a), ns.encode(), name.encode())

    def method(self, klass, name, *types):
        """The method with that name and, when they are given, those parameter types."""
        k = klass
        while k:
            it = P(None)
            while True:
                m = self.d.il2cpp_class_get_methods(k, C.byref(it))
                if not m:
                    break
                if self.d.il2cpp_method_get_name(m).decode() != name:
                    continue
                if not types or (self.d.il2cpp_method_get_param_count(m) == len(types) and all(
                        C.string_at(self.d.il2cpp_type_get_name(self.d.il2cpp_method_get_param(m, i))).decode() == t
                        for i, t in enumerate(types))):
                    return m
            k = self.d.il2cpp_class_get_parent(k)
        raise LookupError(name)

    def call(self, method, obj, *args):
        exc = P(None)
        r = self.d.il2cpp_runtime_invoke(method, obj, (P * max(1, len(args)))(*args), C.byref(exc))
        if exc.value:
            raise ArithmeticError(self.d.il2cpp_class_get_name(self.d.il2cpp_object_get_class(exc.value)).decode())
        return r

    def get(self, obj, prop):
        return self.call(self.method(self.d.il2cpp_object_get_class(obj), "get_" + prop), obj)

    def string(self, s):
        return self.d.il2cpp_string_new(s.encode("utf-8"))

    def text(self, o):
        return C.string_at(self.d.il2cpp_string_chars(o), 2 * self.d.il2cpp_string_length(o)).decode("utf-16-le")

    def culture(self, name):
        if name not in self.cultures:
            m = self.method(self.Culture, "CreateSpecificCulture", "System.String")
            self.cultures[name] = self.call(m, None, self.string(name))
        return self.cultures[name]

    def all_cultures(self):
        kinds = C.c_int32(7)                         # CultureTypes.AllCultures
        a = self.call(self.method(self.Culture, "GetCultures", "System.Globalization.CultureTypes"), None,
                      C.cast(C.byref(kinds), P))
        names = []
        for i in range(self.d.il2cpp_array_length(a)):
            c = P.from_address(a + 32 + 8 * i).value
            neutral = C.c_uint8.from_address(self.d.il2cpp_object_unbox(self.get(c, "IsNeutralCulture"))).value
            name = self.text(self.get(c, "Name"))
            if name and not neutral:
                names.append(name)
        return names

    @staticmethod
    def _ticks(when):
        d = when - datetime.datetime(1, 1, 1)
        return C.c_uint64((d.days * 86400 + d.seconds) * 10_000_000)

    @staticmethod
    def _when(ticks):
        return datetime.datetime(1, 1, 1) + datetime.timedelta(microseconds=(ticks & 0x3FFFFFFFFFFFFFFF) // 10)

    def read(self, text, culture=None):
        """What DateTime reads in the current region (TryParse) or in `culture` (Parse): a datetime, or None."""
        if culture:
            m = self.method(self.DateTime, "Parse", "System.String", "System.IFormatProvider")
            try:
                box = self.call(m, None, self.string(text), self.culture(culture))
            except ArithmeticError:
                return None
            return self._when(C.c_uint64.from_address(self.d.il2cpp_object_unbox(box)).value)
        r = C.c_uint64(0)
        m = self.method(self.DateTime, "TryParse", "System.String", "System.DateTime&")
        ok = self.call(m, None, self.string(text), C.cast(C.byref(r), P))
        return self._when(r.value) if C.c_uint8.from_address(self.d.il2cpp_object_unbox(ok)).value else None

    def write(self, when, culture=None):
        """DateTime.ToString(): the text the game puts in a save, in the current region or in `culture`."""
        t = self._ticks(when)
        if not culture:
            return self.text(self.call(self.method(self.DateTime, "ToString"), C.cast(C.byref(t), P)))
        box = self.d.il2cpp_value_box(self.DateTime, C.byref(t))
        return self.text(self.call(self.method(self.DateTime, "ToString", "System.IFormatProvider"),
                                   self.d.il2cpp_object_unbox(box), self.culture(culture)))

    def offset(self, klass, field):
        return self.d.il2cpp_field_get_offset(self.d.il2cpp_class_get_field_from_name(klass, field.encode()))

    def newest(self, saves, auto=None):
        """The slot SaveSlotManager.GetLatestSaveSlotData takes for the newest ("Game Over", cursor of the list).
        saves: (slot, text of its date); auto: the date of the autosave (slot 21). "empty": it answers a slot
        with nothing in it; None: it answers null. Everything is made in memory, no save file is touched."""
        manager = self.klass("Assembly-CSharp", "Last.Management", "SaveSlotManager")
        data = self.klass("Assembly-CSharp", "Last.Management", "SaveSlotData")
        field = self.d.il2cpp_class_get_field_from_name(manager, b"<SaveSlotDataList>k__BackingField")
        kind = self.d.il2cpp_class_from_type(self.d.il2cpp_field_get_type(field))

        def slot(number, text, full=True):
            p = self.d.il2cpp_object_new(data)
            C.c_int32.from_address(p + self.offset(data, "id")).value = number
            C.c_uint8.from_address(p + self.offset(data, "<IsSuccess>k__BackingField")).value = full
            P.from_address(p + self.offset(data, "timeStamp")).value = self.string(text)
            return p

        items = self.d.il2cpp_object_new(kind)
        self.call(self.method(kind, ".ctor"), items)
        for number, text in saves:
            self.call(self.method(kind, "Add"), items, slot(number, text))
        m = self.d.il2cpp_object_new(manager)
        P.from_address(m + self.offset(manager, "<SaveSlotDataList>k__BackingField")).value = items
        P.from_address(m + self.offset(manager, "<AutoSlot>k__BackingField")).value = slot(21, auto or "", auto is not None)
        P.from_address(m + self.offset(manager, "<SuspendedSlot>k__BackingField")).value = slot(22, "", False)
        no = C.c_uint8(0)
        r = self.call(self.method(manager, "GetLatestSaveSlotData"), m, C.cast(C.byref(no), P), C.cast(C.byref(no), P))
        if not r:
            return None
        full = C.c_uint8.from_address(r + self.offset(data, "<IsSuccess>k__BackingField")).value
        return C.c_int32.from_address(r + self.offset(data, "id")).value if full else "empty"


def teach_the_game():
    """runtime/src/dates.c, as it is, on the game that is loaded: its poll for a few seconds of frames."""
    os.environ["W64_LANG"] = "en-US"
    dll = C.CDLL(str(compile_c(WORK / "dates.dll", [WORK / "glue.c", WORK / "dates.c"], "-shared", "-static-libgcc")))
    dll.poll_frames(400)
    return dll


APP = "12/28/2026 3:07:05 PM"                        # as the app writes (en-US)
PC_OLD, PC_NEW = "2/16/2024 6:14:44 p. m.", "12/30/2026 6:14:44 p. m."      # as a PC in es-US writes


def with_the_game(folder):
    g = Game(folder)
    dates = [datetime.datetime(2024, m, day, h, 14, 44) for m in range(1, 13) for day in (1, 12, 13, 28) for h in (0, 9, 12, 15)]
    texts, unbuildable = {}, []
    for name in g.all_cultures():
        try:
            texts[name] = [(g.write(d, name), d) for d in dates]
        except ArithmeticError:
            unbuildable.append(name)
    before = {n: [g.read(t) for t, _ in v] for n, v in texts.items()}
    written = [g.write(d) for d in dates]
    check(written == [t for t, _ in texts["en-US"]], "the region of the game is not en-US")
    check(g.read("2/16/2024 6:14:44 p. m.") is None, "this game already reads \"p. m.\": nothing to prove")
    app = [("solo app", [(1, APP), (2, "12/27/2026 9:00:00 AM")], None, 1),
           ("solo app, older autosave", [(1, APP)], "12/20/2026 8:00:00 PM", 1),
           ("app newer than PC", [(1, APP), (2, PC_OLD)], "12/20/2026 8:00:00 PM", 1)]
    for what, saves, auto, want in app:
        check(g.newest(saves, auto) == want, "before, %s: the newest is not slot %r" % (what, want))

    dll = teach_the_game()

    after = {n: [g.read(t) for t, _ in v] for n, v in texts.items()}
    check([g.write(d) for d in dates] == written, "what the game writes has changed")
    total = dict(right=0, gained=0, swapped=0, lost=0)
    swapped = set()
    for n, v in texts.items():
        for (text, true), x, y in zip(v, before[n], after[n]):
            if x == true:
                total["right"] += 1
                total["lost"] += y != true
            elif y == true:
                total["gained"] += 1
            elif x != y:
                total["swapped"] += 1
                swapped.add(n)
    print("  %d cultures (%d cannot be built), %d texts: right before %d, of those changed %d; newly right %d; "
          "newly read with day and month swapped %d" % (len(texts), len(unbuildable), sum(map(len, texts.values())),
                                                        total["right"], total["lost"], total["gained"], total["swapped"]))
    check(total["lost"] == 0, "%d dates that were right are not any more" % total["lost"])
    for n in ("es-US", "es-PR", "es-PA"):
        check(after[n] == [d for _, d in texts[n]], "not every date of %s is read" % n)
    check(sorted(swapped) == DAY_FIRST, "the cultures with swapped dates are %s" % sorted(swapped))
    check(g.read("0/5/2024 6:14:44 p. m.") is None and g.read("2/30/2024 6:14:44 p. m.") is None, "an impossible date is read")
    # The date text of a PC save, put in the form en-US reads: it gives that date back, and the game writes it the same way.
    for old, want in (("23/11/2023 07:38:23 a. m.", datetime.datetime(2023, 11, 23, 7, 38, 23)),
                      ("31/01/2025 12:05:09 p. m.", datetime.datetime(2025, 1, 31, 12, 5, 9)),
                      ("18/03/2024 12:00:00 a. m.", datetime.datetime(2024, 3, 18, 0, 0, 0)),
                      ("19/07/2024 12:00:00 p. m.", datetime.datetime(2024, 7, 19, 12, 0, 0))):
        out = C.create_string_buffer(64)
        ok = dll.fix_one(old.encode(), C.c_longlong(0), out, 64)
        check(ok == 1 and g.read(out.value.decode()) == want, "save date %r is not read as %s" % (old, want))
        check(out.value.decode() == g.write(want), "save date %r does not match what the game writes: %r, not %r"
              % (old, out.value.decode(), g.write(want)))
    fixed = g.write(datetime.datetime(2026, 12, 30, 8, 0, 0))
    check(fixed == "12/30/2026 8:00:00 AM", "the game writes %r" % fixed)
    check(g.newest([(1, APP), (2, fixed)]) == 2, "the newest save is not the one whose text the game writes back")
    for what, saves, auto, want in app:
        check(g.newest(saves, auto) == want, "after, %s: the newest is not slot %r" % (what, want))
    # A PC save newer than every save of the app is read but not found by its text: the game falls on the autosave.
    print("  newest, PC save newer than the app's, with autosave: %r; all from the PC: %r" % (
        g.newest([(1, APP), (2, PC_NEW)], "2/15/2024 1:00:00 p. m."),
        g.newest([(1, PC_OLD), (2, PC_NEW)], "2/15/2024 1:00:00 p. m.")))


def main():
    work = WORK
    if len(sys.argv) > 1:                                # one folder per game, so that several can run at once
        work = WORK.with_name(WORK.name + "-" + re.sub(r"\W+", "-", pathlib.Path(sys.argv[1]).name).lower())
    prepare(work)
    region_of_the_runtime()
    words_of_dates_c()
    dates_of_saves()
    if len(sys.argv) > 1:
        with_the_game(sys.argv[1])
    print("test_region: %s" % ("%d failures" % len(failures) if failures else "OK"))
    sys.stdout.flush()
    if len(sys.argv) > 1:
        os._exit(1 if failures else 0)               # the game's runtime has threads that do not end
    shutil.rmtree(WORK, ignore_errors=True)
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
