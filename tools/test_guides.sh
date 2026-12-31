#!/bin/bash
# Tests the second-screen guide across all six games with invented data:
#   - runs tools/deck/prueba_guia2.sh (guide.c truncation, ff2.json/GuideView, VistaGuia, PruebaGuia2);
#   - tests guide.c bag-item parsing ('i' only at token start followed by a digit) and bounded copy of g_ask;
#   - tests Guide.java with missing keys in say / short count and with sentence() zero-pruning;
#   - validates ff1.json..ff6.json and the Spanish wording fixes in ff3.json and ff5.json.
# Writes only inside work/; exits 0 only if every check passes.
cd "$(dirname "$0")/../.." || exit 1
R=$(pwd -W 2>/dev/null || pwd)
W="$R/work/guides"
rm -rf "$W"
mkdir -p "$W/c" "$W/java/org/ffpr/android" "$W/tmp"
export TEMP="$W/tmp" TMP="$W/tmp" TMPDIR="$W/tmp"
mal=0

# --- 1. Existing FF I/II guide suite (also verifies VistaGuia superclass lookup) ---
BASE=${BASE:-ecbeb68} bash tools/deck/prueba_guia2.sh || mal=1

# --- 2. guide.c: 'i' token parsing and bounded copy of g_ask ---
cp port/runtime/src/guide.c "$W/c/guide.c" && cp tools/deck/vista/guia2/fake/managed.h "$W/c/" || exit 1
cat > "$W/c/test_bag.c" <<'EOF'
#include "managed.h"
#include <stdarg.h>

void w64_log(const char *f, ...) { va_list a; va_start(a, f); vfprintf(stderr, f, a); va_end(a); fputc('\n', stderr); }
uint64_t w64_thread_id(void) { return 1; }
static uint64_t now_ns;
uint64_t w64_now_ns(void) { return now_ns += 1000000; }
int w64_deck_game(void) { return 5; }
int game_state(CPU *c) { (void)c; return GS_PLAYER; }
char *w16_to_utf8(const uint16_t *s, int n) { char *u = malloc((size_t)n + 1); for (int i = 0; i < n; i++) u[i] = s[i] < 128 ? (char)s[i] : '?'; u[n] = 0; return u; }

enum { CLS_NONE, CLS_STORE, CLS_BITS_HOLDER, CLS_USER, CLS_MESSAGE, CLS_RECORD, CLS_SAVED, CLS_LIST, CLS_SET, CLS_DICT, CLS_COUNT };
static const char *cls_name[CLS_COUNT] = { "", "DataStorage", "BitsHolder", "UserDataManager", "MessageManager", "PictureBookSaveManager", "PictureBookSaveData", "List", "HashSet", "Dictionary" };
struct reg { uint64_t obj; int cls; };
static struct reg regs[8192]; static int nregs;
static uint64_t mkobj(int cls, size_t size) { uint64_t o = (uint64_t)(uintptr_t)calloc(1, size); if (nregs < 8192) { regs[nregs].obj = o; regs[nregs].cls = cls; nregs++; } return o; }
static void put64(uint64_t o, int at, uint64_t v) { memcpy((void *)(uintptr_t)(o + at), &v, 8); }
static void put32(uint64_t o, int at, uint32_t v) { memcpy((void *)(uintptr_t)(o + at), &v, 4); }

uint64_t class_of(CPU *c, const char *a, const char *ns, const char *n) { (void)c; (void)a; (void)ns; for (int i = 0; i < CLS_COUNT; i++) if (!strcmp(cls_name[i], n)) return (uint64_t)i; return 0; }
uint64_t class_of_object(CPU *c, uint64_t o) { (void)c; for (int i = 0; i < nregs; i++) if (regs[i].obj == o) return (uint64_t)regs[i].cls; return 0; }
const char *class_name(CPU *c, uint64_t k) { (void)c; return k < CLS_COUNT ? cls_name[k] : ""; }

enum { M_STORE, M_USER, M_TEXTS, M_MAP, M_AREA, M_MESSAGE, M_RECORD, M_SAVED, M_WORDS, M_LEARNED, M_BEATEN, M_EVER, M_BAG, M_COUNT };
static struct { int cls; const char *name; int n; } methods[M_COUNT] = {
    [M_STORE] = { CLS_STORE, "get_Instance", 0 }, [M_USER] = { CLS_USER, "Instance", 0 }, [M_TEXTS] = { CLS_MESSAGE, "get_Instance", 0 },
    [M_MAP] = { CLS_USER, "get_CurrentMapId", 0 }, [M_AREA] = { CLS_USER, "get_CurrentAreaId", 0 }, [M_MESSAGE] = { CLS_MESSAGE, "GetMessage", 2 },
    [M_RECORD] = { CLS_RECORD, "Instance", 0 }, [M_SAVED] = { CLS_RECORD, "get_SaveData", 0 },
    [M_WORDS] = { CLS_USER, "get_OwnedKeyWaordList", 0 }, [M_LEARNED] = { CLS_USER, "get_LearnedAbilityList", 0 },
    [M_BEATEN] = { CLS_SAVED, "get_MonsterDefeats", 0 }, [M_EVER] = { CLS_SAVED, "get_ScenarioFlags", 0 },
    [M_BAG] = { CLS_USER, "SearchOwnedItem", 1 },
};
uint64_t method_of(CPU *c, uint64_t k, const char *n, int p) { (void)c; for (int i = 0; i < M_COUNT; i++) if ((uint64_t)methods[i].cls == k && !strcmp(methods[i].name, n) && methods[i].n == p) return (uint64_t)i + 1; return 0; }

static struct { int cls; const char *name; int at; } fields[] = {
    { CLS_STORE, "scenario", 16 }, { CLS_STORE, "treasure", 24 }, { CLS_STORE, "global", 32 }, { CLS_BITS_HOLDER, "bits", 16 },
    { CLS_LIST, "_items", 16 }, { CLS_LIST, "_size", 24 }, { CLS_SET, "_slots", 16 }, { CLS_SET, "_lastIndex", 24 },
    { CLS_DICT, "entries", 16 }, { CLS_DICT, "count", 24 },
};
enum { F_CLASS_GET_FIELD_FROM_NAME = 1001, F_FIELD_GET_OFFSET, F_GC_DISABLE, F_GC_ENABLE, F_STRING_NEW, F_DOMAIN_GET };
uint64_t api(const char *n) {
    if (strstr(n, "class_get_field_from_name")) return F_CLASS_GET_FIELD_FROM_NAME;
    if (strstr(n, "field_get_offset")) return F_FIELD_GET_OFFSET;
    if (strstr(n, "gc_disable")) return F_GC_DISABLE;
    if (strstr(n, "gc_enable")) return F_GC_ENABLE;
    if (strstr(n, "string_new")) return F_STRING_NEW;
    if (strstr(n, "domain_get")) return F_DOMAIN_GET;
    return 2000;
}
static uint64_t fake_string(const char *s, int n) {
    if (n < 0) n = (int)strlen(s);
    uint64_t o = (uint64_t)(uintptr_t)calloc(1, 32 + 2 * ((size_t)n + 1));
    put32(o, 16, (uint32_t)n);
    for (int i = 0; i < n; i++) { uint16_t u = (unsigned char)s[i]; memcpy((void *)(uintptr_t)(o + 20 + 2 * (uint64_t)i), &u, 2); }
    return o;
}
uint64_t w64_call(CPU *c, uint64_t fn, int n, ...) {
    (void)c; (void)n;
    va_list a; va_start(a, n);
    uint64_t r = 0;
    if (fn == F_CLASS_GET_FIELD_FROM_NAME) {
        uint64_t k = va_arg(a, uint64_t); const char *name = va_arg(a, const char *);
        for (size_t i = 0; i < sizeof fields / sizeof fields[0]; i++)
            if ((uint64_t)fields[i].cls == k && !strcmp(fields[i].name, name)) r = (uint64_t)i + 1;
    } else if (fn == F_FIELD_GET_OFFSET) {
        uint64_t id = va_arg(a, uint64_t);
        r = id && id <= sizeof fields / sizeof fields[0] ? (uint64_t)fields[id - 1].at : 0;
    } else if (fn == F_STRING_NEW) r = fake_string(va_arg(a, const char *), -1);
    va_end(a);
    return r;
}

static uint64_t g_store, g_user, g_record, g_saved, g_list, g_set, g_dict;
static int g_bag_calls[64]; static int g_nbag;
static uint64_t box_int(int v) { uint64_t b = mkobj(CLS_NONE, 32); put32(b, 16, (uint32_t)v); return b; }
static uint64_t bits_array(void) { uint64_t a = mkobj(CLS_NONE, 48); put32(a, 24, 4); put32(a, 32, 1); return a; }
static void build(void) {
    uint64_t s = mkobj(CLS_BITS_HOLDER, 64), t = mkobj(CLS_BITS_HOLDER, 64);
    put64(s, 16, bits_array()); put64(t, 16, bits_array());
    g_store = mkobj(CLS_STORE, 64); put64(g_store, 16, s); put64(g_store, 24, t); put64(g_store, 32, 1);
    g_user = mkobj(CLS_USER, 64); g_record = mkobj(CLS_RECORD, 64); g_saved = mkobj(CLS_SAVED, 64);
    uint64_t arr = mkobj(CLS_NONE, 32); put32(arr, 24, 0);
    g_list = mkobj(CLS_LIST, 64); put64(g_list, 16, arr); put64(g_list, 24, 0);
    g_set = mkobj(CLS_SET, 64); put64(g_set, 16, arr); put64(g_set, 24, 0);
    g_dict = mkobj(CLS_DICT, 64); put64(g_dict, 16, arr); put64(g_dict, 24, 0);
}
uint64_t invoke(CPU *c, uint64_t m, uint64_t o, void **args, int *failed) {
    (void)c; (void)o;
    if (failed) *failed = 0;
    switch (m - 1) {
    case M_STORE: return g_store;
    case M_USER: return g_user;
    case M_TEXTS: return 1;
    case M_MAP: { static uint64_t b; if (!b) b = box_int(1); return b; }
    case M_AREA: { static uint64_t b; if (!b) b = box_int(1); return b; }
    case M_MESSAGE: return fake_string("Test", 4);
    case M_RECORD: return g_record;
    case M_SAVED: return g_saved;
    case M_WORDS: return g_list;
    case M_LEARNED: return g_set;
    case M_BEATEN: return g_dict;
    case M_EVER: return g_list;
    case M_BAG: {
        int id = *(int *)args[0];
        if (g_nbag < 64) g_bag_calls[g_nbag++] = id;
        return id == 42 ? 1 : 0;
    }
    }
    return 0;
}
void w64_guide_poll(CPU *c);
size_t w64_guide_json(unsigned *seq, char *to, size_t cap);
void w64_guide_want(int want);
void w64_guide_areas(const char *areas);
int main(void) {
    static char buf[32768];
    build();
    w64_guide_want(1);
    w64_guide_areas("16:79 c1:MSG_ITEM_NAME_12 item:10 ia fooi9 i i42");
    for (int i = 0; i < 4000; i++) w64_guide_poll(NULL);
    unsigned seq = 0;
    size_t n = w64_guide_json(&seq, buf, sizeof buf);
    if (!n) { fprintf(stderr, "FAIL guide.c: empty json\n"); return 1; }
    buf[n] = 0;
    if (g_nbag == 0) { fprintf(stderr, "FAIL guide.c: BAG was never called for i42\n"); return 1; }
    for (int i = 0; i < g_nbag; i++) if (g_bag_calls[i] != 42) {
        fprintf(stderr, "FAIL guide.c: unexpected BAG call id=%d (expected only 42)\n", g_bag_calls[i]);
        return 1;
    }
    if (!strstr(buf, "\"i\":[42]")) {
        fprintf(stderr, "FAIL guide.c: expected \"i\":[42] in json: %s\n", buf);
        return 1;
    }
    printf("PASS guide.c: token parsing queried only i42 and emitted \"i\":[42]\n");
    return 0;
}
EOF
CC="C:/msys64/ucrt64/bin/clang.exe"
[ -x "$CC" ] || CC="C:/msys64/ucrt64/bin/gcc.exe"
[ -x "$CC" ] || CC=gcc
if "$CC" -O1 -Wall -Wextra -o "$W/c/test_bag.exe" "$W/c/guide.c" "$W/c/test_bag.c" -lpthread > "$W/c/compila.log" 2>&1; then
    grep -v "test_bag.c" "$W/c/compila.log" | grep -q "warning" && { echo "FAIL guide.c warnings:"; grep "warning" "$W/c/compila.log"; mal=1; }
    "$W/c/test_bag.exe" || mal=1
else
    echo "FAIL compile test_bag.c:"; head -20 "$W/c/compila.log"; mal=1
fi
cp tools/deck/vista/guia2/test_guide_bounds.c "$W/c/test_guide_bounds.c" || exit 1
if "$CC" -O1 -Wall -Wextra -I"$W/c" -o "$W/c/test_guide_bounds.exe" "$W/c/test_guide_bounds.c" -lpthread > "$W/c/bounds.log" 2>&1; then
    "$W/c/test_guide_bounds.exe" || mal=1
else
    echo "FAIL compile test_guide_bounds.c:"; head -20 "$W/c/bounds.log"; mal=1
fi
grep -q "strcpy(want, g_ask)" port/runtime/src/guide.c && { echo "FAIL guide.c: unbounded strcpy(want, g_ask) still present"; mal=1; } || echo "PASS guide.c: no unbounded strcpy(want, g_ask)"

# --- 3. Guide.java: missing say keys / short count and sentence() zero-pruning ---
mkdir -p "$W/java-src/port/android/app/src" "$W/java-src/tools/deck/vista" "$W/java-out"
cp -r port/android/app/src/main "$W/java-src/port/android/app/src/" || exit 1
cp tools/deck/vista.sh "$W/java-src/tools/deck/" && cp tools/deck/vista/*.java "$W/java-src/tools/deck/vista/" || exit 1
cat > "$W/java-src/tools/deck/vista/TestGuideFixes.java" <<'EOF'
package org.ffpr.android;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class TestGuideFixes {
    private static String bits(int... on) {
        int[] w = new int[4];
        for (int b : on) w[b / 32] |= 1 << (b % 32);
        StringBuilder s = new StringBuilder();
        for (int x : w) s.append(String.format("%08x", x));
        return s.toString();
    }
    private static JSONObject baseSay() throws Exception {
        JSONArray count = new JSONArray();
        for (int i = 0; i < 7; i++) count.put(new JSONArray().put("{n} item" + i).put("{n} items" + i));
        return new JSONObject()
            .put("elsewhere", "Elsewhere")
            .put("outside", "Outside")
            .put("money", "gil")
            .put("empty", "an empty chest")
            .put("last", "Last: {list}")
            .put("more", "{list}+")
            .put("here", new JSONArray().put("{n} chest").put("{n} chests"))
            .put("hidden_here", new JSONArray().put("{n} hidden").put("{n} hidden"))
            .put("hidden_too", new JSONArray().put("{n} hidden").put("{n} hidden"))
            .put("count", count);
    }
    private static JSONObject baseData(JSONObject say, JSONArray warnings) throws Exception {
        return new JSONObject()
            .put("game", 5)
            .put("say", new JSONObject().put("en", say).put("es", say))
            .put("warnings", warnings)
            .put("hints", new JSONArray())
            .put("chests", new JSONArray().put(new JSONArray().put(10).put(2).put(1).put(10).put(10)))
            .put("hidden", new JSONArray().put(new JSONArray().put(11).put(2).put(1).put(20).put(20)))
            .put("places", new JSONArray().put(new JSONArray().put(2).put("1").put(1).put(0)))
            .put("later", new JSONArray())
            .put("lost", new JSONArray().put(new JSONArray().put(10).put("-").put(0)));
    }
    private static String state(int area, int[] s, int[] t) throws Exception {
        return new JSONObject()
            .put("game", 5).put("loaded", true).put("map", 1).put("area", area)
            .put("s", bits(s)).put("t", bits(t))
            .put("areas", new JSONObject().put("2", "Place 2")).toString();
    }
    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }
    @Test public void missingSayAndShortCount() throws Exception {
        String[] drop = { "outside", "elsewhere", "empty", "hidden_too", "hidden_here" };
        for (String key : drop) {
            JSONObject say = baseSay();
            say.remove(key);
            JSONObject w = new JSONObject()
                .put("id", "w_" + key).put("p", 1)
                .put("kind", 0).put("in", "t").put("ids", new JSONArray().put(10))
                .put("from", new JSONArray().put(1)).put("late", new JSONArray().put(5))
                .put("at", new JSONArray().put(key.equals("outside") ? 1 : 2))
                .put("en", new JSONObject().put("text", "Get {n}."));
            Guide g = new Guide(baseData(say, new JSONArray().put(w)).toString(), "en");
            Guide.Screen sc = g.look(state(key.equals("empty") ? 3 : 2, new int[]{1, 5}, new int[]{}), Guide.HINTS);
            check(sc.ready, "missing " + key + " must keep guide ready");
            sc = g.look(state(3, new int[]{1}, new int[]{}), Guide.HINTS);
            check(sc.ready, "missing " + key + " away must keep guide ready");
            sc = g.look(state(2, new int[]{1}, new int[]{}), Guide.HINTS);
            check(sc.ready, "missing " + key + " at area 2 must keep guide ready");
        }
        JSONObject shortSay = baseSay();
        JSONArray sc5 = new JSONArray();
        for (int i = 0; i < 5; i++) sc5.put(new JSONArray().put("{n} item" + i).put("{n} items" + i));
        shortSay.put("count", sc5);
        for (int kind : new int[]{5, 6}) {
            JSONObject w = new JSONObject()
                .put("id", "w_kind_" + kind).put("p", 1)
                .put("kind", kind).put("in", "s").put("ids", new JSONArray().put(20))
                .put("from", new JSONArray().put(1)).put("last", new JSONArray().put(1))
                .put("en", new JSONObject().put("text", "Get {n}."));
            Guide g = new Guide(baseData(shortSay, new JSONArray().put(w)).toString(), "en");
            Guide.Screen sc = g.look(state(2, new int[]{1}, new int[]{}), Guide.HINTS);
            check(sc.ready && sc.strip != null, "short count kind=" + kind + " must not crash");
        }
        System.out.println("PASS Guide.java: missing say keys and short count");
    }
    @Test public void sentenceZeroPruning() throws Exception {
        String[][] cases = {
            { "Get all: {n} chests, {m} enemy.", "10", "20", "Get all: 1 chests." },
            { "Get all: {n} chests, {m} enemy!", "10", "20", "Get all: 1 chests!" },
            { "Get all: {n} chests, {m} enemy", "10", "20", "Get all: 1 chests" },
            { "Get all: {n} chest, {m} enemy.", "20", "10", "Get all: 1 enemy." },
            { "Still missing: treasures {n}, enemies {m}.", "10", "20", "Still missing: treasures 1." },
        };
        for (String[] tc : cases) {
            boolean chestFirst = tc[1].equals("10");
            JSONObject w = new JSONObject()
                .put("id", "w_sent").put("p", 1)
                .put("kind", 0).put("in", "t").put("ids", new JSONArray().put(10))
                .put("also", new JSONArray().put(new JSONObject().put("kind", 1).put("in", "m").put("ids", new JSONArray().put(99))))
                .put("from", new JSONArray().put(1))
                .put("en", new JSONObject().put("text", tc[0]).put("one", tc[0]));
            JSONObject d = baseData(baseSay(), new JSONArray().put(w));
            Guide g = new Guide(d.toString(), "en");
            JSONObject st = new JSONObject()
                .put("game", 5).put("loaded", true).put("map", 1).put("area", 2)
                .put("s", bits(1)).put("t", bits(chestFirst ? new int[]{} : new int[]{10}))
                .put("m", new JSONArray(chestFirst ? new int[]{99} : new int[]{}))
                .put("areas", new JSONObject().put("2", "Place 2"));
            Guide.Screen sc = g.look(st.toString(), Guide.HINTS);
            check(sc.lines.size() == 1, "expected 1 line for " + tc[0]);
            String got = sc.lines.get(0).text;
            check(got.equals(tc[3]), "sentence mismatch for '" + tc[0] + "': expected '" + tc[3] + "', got '" + got + "'");
        }
        System.out.println("PASS Guide.java: sentence() zero-pruning");
    }
}
EOF
CLASE=TestGuideFixes bash "$W/java-src/tools/deck/vista.sh" "$W/java-src" "$W/java-out" "" > "$W/java-out/test.log" 2>&1 || { echo "FAIL TestGuideFixes:"; grep -v "^	at " "$W/java-out/test.log" | head -30; mal=1; }
grep -aE "^(PASS |OK \(|FAILURES)" "$W/java-out/test.log" | head -10

# --- 4. Data JSON checks (all 6 valid + ff3/ff5 Spanish wording fixes) ---
cat > "$W/check_json.py" <<'EOF'
import json, sys

for n in range(1, 7):
    path = f"port/android/app/src/main/assets/guide/ff{n}.json"
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    if data.get("game") != n:
        print(f"FAIL {path}: game={data.get('game')}")
        sys.exit(1)

with open("port/android/app/src/main/assets/guide/ff3.json", encoding="utf-8") as f:
    ff3 = f.read()
if "Sudoeste" in ff3:
    print("FAIL ff3.json: still contains 'Sudoeste'")
    sys.exit(1)
if "suroeste de Saronia" not in ff3:
    print("FAIL ff3.json: missing 'suroeste de Saronia'")
    sys.exit(1)

with open("port/android/app/src/main/assets/guide/ff5.json", encoding="utf-8") as f:
    ff5 = f.read()
if "llegar al piso P1." in ff5:
    print("FAIL ff5.json: Tower of Walse 1F hint says 'llegar al piso P1.' (must be 'piso PB')")
    sys.exit(1)
if "llegar al piso PB." not in ff5:
    print("FAIL ff5.json: missing 'llegar al piso PB.' for Tower of Walse 1F")
    sys.exit(1)
if "dos cajas" in ff5:
    print("FAIL ff5.json: still contains 'dos cajas'")
    sys.exit(1)
if "dos cofres" not in ff5:
    print("FAIL ff5.json: missing 'dos cofres'")
    sys.exit(1)

print("PASS json: ff1..ff6 valid, ff3 'suroeste' and ff5 'piso PB'/'dos cofres'")
EOF
python -X utf8 "$W/check_json.py" || mal=1

[ $mal = 0 ] && echo "ALL GUIDE TESTS PASSED" || echo "GUIDE TESTS FAILED"
exit $mal
