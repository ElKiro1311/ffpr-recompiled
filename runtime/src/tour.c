/* Map tour, for tests only (nothing is compiled without W64_TOUR; the app never has it). From its own main
 * thread, the game is asked to go to a map in the same way a door does, and each change of state is logged.
 *   map:<map>:<point>      go to that map                       ([input] commands, user32.c)
 *   flee:                  leave the battle
 *   weak:1                 from now on the enemies have one point of life (weak:0 = no more)
 *   fight:<monster party>  start that battle (needs W64_TOUR_PARTY=<GetData<MonsterParty>>:<its MethodInfo slot>)
 *   peek:<address>[>offset...][*count]  log memory as 8-byte words (hexadecimal); each '>' follows the pointer found there
 *   find:<address>[>offset...][*max]    log where the 8-byte word of that address is found again (the objects of a class) */
#define _GNU_SOURCE
#include "w64.h"
#ifdef W64_TOUR
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <sys/uio.h>
#include <sys/mman.h>

static int peek(uint64_t a, void *to, size_t n)
{
    struct iovec l = { to, n }, r = { (void *)(uintptr_t)a, n };
    return process_vm_readv(getpid(), &l, 1, &r, 1, 0) == (ssize_t)n;
}
static int follow(const char *text, char **e, uint64_t *a)
{
    *a = strtoull(text, e, 16);
    while (**e == '>') {
        uint64_t p = 0;
        if (!peek(*a, &p, 8)) { w64_log("[peek] %s: nothing at %#llx", text, (unsigned long long)*a); return 0; }
        *a = p + strtoull(*e + 1, e, 16);
    }
    return 1;
}
void w64_tour_find(const char *text)
{
    char *e = NULL, line[256], b[40 * 18]; size_t o = 0; int n = 0;
    uint64_t a, want = 0, *buf = malloc(1 << 20);
    if (!buf || !follow(text, &e, &a)) { free(buf); return; }
    if (!peek(a, &want, 8) || !want) { w64_log("[find] %s: nothing at %#llx", text, (unsigned long long)a); free(buf); return; }
    int max = *e == '*' ? atoi(e + 1) : 40;
    FILE *f = fopen("/proc/self/maps", "r");
    b[0] = 0;
    while (f && n < max && fgets(line, sizeof line, f)) {
        unsigned long long lo, hi; char pr[8];
        if (sscanf(line, "%llx-%llx %7s", &lo, &hi, pr) != 3 || pr[0] != 'r' || pr[1] != 'w' || strstr(line, "/dev/") || strstr(line, "dmabuf")) continue;
        for (uint64_t p = lo; p < hi && n < max; p += 1 << 20) {
            size_t len = hi - p < 1 << 20 ? hi - p : 1 << 20;
            unsigned char in[256]; int used = 0;         /* (much of the address space is only reserved) */
            if (mincore((void *)(uintptr_t)p, len, in)) continue;
            for (size_t i = 0; i < (len + 4095) / 4096; i++) used |= in[i];
            if (!(used & 1) || !peek(p, buf, len)) continue;
            for (size_t i = 0; i < len / 8 && n < max; i++) {
                if (buf[i] != want || p + 8 * i == (uint64_t)(uintptr_t)&want) continue;
                o += (size_t)snprintf(b + o, sizeof b - o, " %llx", (unsigned long long)(p + 8 * i)); n++;
                if (n % 30 == 0) { w64_log("[find] %s +%s", text, b); o = 0; b[0] = 0; }
            }
        }
    }
    if (f) fclose(f);
    free(buf);
    w64_log("[find] %s = %llx: %d:%s", text, (unsigned long long)want, n, b);
}
void w64_tour_peek(const char *text)
{
    char *e = NULL;
    uint64_t a, v[64];
    if (!follow(text, &e, &a)) return;
    int n = *e == '*' ? atoi(e + 1) : 8;
    if (n < 1 || n > 64) n = 64;
    if (!peek(a, v, 8 * (size_t)n)) { w64_log("[peek] %s: nothing at %#llx", text, (unsigned long long)a); return; }
    char b[64 * 18]; size_t o = 0;
    for (int i = 0; i < n; i++) o += (size_t)snprintf(b + o, sizeof b - o, " %llx", (unsigned long long)v[i]);
    w64_log("[peek] %s @%llx:%s", text, (unsigned long long)a, b);
}

static volatile int g_want_map = -1, g_want_point, g_want_fight = -1, g_want_flee;
void w64_tour_map(int map, int point) { g_want_point = point; g_want_map = map; }
void w64_tour_fight(int party) { g_want_fight = party; }
void w64_tour_flee(void) { g_want_flee = 1; }
void w64_tour_win(void) { g_want_flee = 2; }
static char g_want_event[64]; static volatile int g_event_ready, g_want_state = -1;
void w64_tour_event(const char *script) { snprintf(g_want_event, sizeof g_want_event, "%s", script); g_event_ready = 1; }
void w64_tour_state(int state) { g_want_state = state; }

static uint64_t api(const char *name)
{
    w64_module_t *m = w64_module_find("GameAssembly.dll");
    uint64_t f = m && m->attached ? w64_module_export(m, name) : 0;
    return f;
}
#define API(n) static uint64_t f_##n; if (!f_##n) f_##n = api("il2cpp_" #n)
static uint64_t class_of(CPU *c, const char *assembly, const char *ns, const char *name)
{
    API(domain_get); API(domain_assembly_open); API(assembly_get_image); API(class_from_name);
    uint64_t d = w64_call(c, f_domain_get, 0), a = d ? w64_call(c, f_domain_assembly_open, 2, d, (uint64_t)(uintptr_t)assembly) : 0;
    uint64_t i = a ? w64_call(c, f_assembly_get_image, 1, a) : 0;
    return i ? w64_call(c, f_class_from_name, 3, i, (uint64_t)(uintptr_t)ns, (uint64_t)(uintptr_t)name) : 0;
}
static uint64_t method_of(CPU *c, uint64_t klass, const char *name, int n)
{
    API(class_get_method_from_name);
    return klass ? w64_call(c, f_class_get_method_from_name, 3, klass, (uint64_t)(uintptr_t)name, (uint64_t)(int64_t)n) : 0;
}
static uint64_t class_of_object(CPU *c, uint64_t o) { API(object_get_class); return o ? w64_call(c, f_object_get_class, 1, o) : 0; }
static uint64_t invoke(CPU *c, uint64_t method, uint64_t obj, void **args, int *failed)
{
    API(runtime_invoke);
    uint64_t exc = 0;
    if (failed) *failed = 1;
    if (!method) return 0;
    uint64_t r = w64_call(c, f_runtime_invoke, 4, method, obj, (uint64_t)(uintptr_t)args, (uint64_t)(uintptr_t)&exc);
    if (exc) {
        API(class_get_name);
        w64_log("[tour] exception %s", (const char *)(uintptr_t)w64_call(c, f_class_get_name, 1, class_of_object(c, exc)));
        return 0;
    }
    if (failed) *failed = 0;
    return r;
}
static uint64_t find_object(CPU *c, uint64_t klass)
{
    API(class_get_type); API(type_get_object);
    static uint64_t m;
    if (!m) m = method_of(c, class_of(c, "UnityEngine.CoreModule", "UnityEngine", "Object"), "FindObjectOfType", 1);
    if (!klass) return 0;
    void *args[1] = { (void *)(uintptr_t)w64_call(c, f_type_get_object, 1, w64_call(c, f_class_get_type, 1, klass)) };
    return invoke(c, m, 0, args, NULL);
}
static uint64_t field(CPU *c, uint64_t obj, const char *name)
{
    API(class_get_field_from_name); API(field_get_offset);
    uint64_t f = obj ? w64_call(c, f_class_get_field_from_name, 2, class_of_object(c, obj), (uint64_t)(uintptr_t)name) : 0;
    return f ? rd64(obj + (uint32_t)w64_call(c, f_field_get_offset, 1, f)) : 0;
}
/* -1 = not in the game proper (title, loading the scene) */
static int game_state(CPU *c)
{
    static uint64_t mi, mc;
    uint64_t k = class_of(c, "Assembly-CSharp", "Last.Management", "SceneManager");
    if (!mi) { mi = method_of(c, k, "get_Instance", 0); mc = method_of(c, k, "GetCurrentSubSceneManager", 0); }
    uint64_t sm = invoke(c, mi, 0, NULL, NULL), sub = sm ? invoke(c, mc, sm, NULL, NULL) : 0;
    if (!sub) return -1;
    API(class_get_name);
    uint64_t ks = class_of_object(c, sub);
    if (strcmp((const char *)(uintptr_t)w64_call(c, f_class_get_name, 1, ks), "SubSceneManagerMainGame")) return -1;
    uint64_t box = invoke(c, method_of(c, ks, "GetCurrentState", 0), sub, NULL, NULL);
    return box ? (int)rd32(box + 16) : -1;
}
static uint64_t event_procedure(CPU *c) { return field(c, find_object(c, class_of(c, "Assembly-CSharp", "", "MainGame")), "eventProcedure"); }
static void go_to_map(CPU *c, int map, int point)
{
    API(object_new); API(gchandle_new);
    uint64_t ep = event_procedure(c), k = class_of(c, "Assembly-CSharp", "Last.Map", "LoadData");
    uint64_t ld = ep && k ? w64_call(c, f_object_new, 1, k) : 0;
    int failed = 1, view = 0; uint8_t no = 0;
    if (ld) {
        w64_call(c, f_gchandle_new, 2, ld, 0ull);
        invoke(c, method_of(c, k, ".ctor", 0), ld, NULL, &failed);
        void *a[3] = { &map, &point, &view };
        if (!failed) invoke(c, method_of(c, k, "NextMapData", 3), ld, a, &failed);
        void *b[3] = { (void *)(uintptr_t)ld, &no, &no };
        if (!failed) invoke(c, method_of(c, class_of_object(c, ep), "EventGotoMap", 3), ep, b, &failed);
    }
    w64_log("[tour] map %d point %d: %s", map, point, failed ? "REFUSED" : "asked");
}
static void start_fight(CPU *c, int party)
{
    uint64_t ep = event_procedure(c), get = 0, slot = 0, data = 0;
    const char *e = getenv("W64_TOUR_PARTY");
    int failed = 1, zero = 0; uint8_t yes = 1;
    if (e) sscanf(e, "%llx:%llx", (unsigned long long *)&get, (unsigned long long *)&slot);
    uint64_t k = class_of(c, "Assembly-CSharp", "Last.Data.Master", "MasterManager"), mm = find_object(c, k);
    if (mm && get && slot && rd64(slot)) data = w64_call(c, get, 3, mm, (uint64_t)(uint32_t)party, rd64(slot));
    if (ep && data) {
        void *a[5] = { (void *)(uintptr_t)data, &yes, &zero, &zero, &zero };
        uint64_t ke = class_of_object(c, ep), m = 0;
        for (int n = 5; n >= 3 && !m; n--) m = method_of(c, ke, "EventEncount", n);
        invoke(c, m, ep, a, &failed);
    }
    w64_log("[tour] fight %d: %s%s", party, failed ? "REFUSED" : "asked", data ? "" : " (no data)");
}
/* Ends the battle: 1 = the party has run away, 2 = the party has won (its results window follows). */
static void end_battle(CPU *c, int how)
{
    uint64_t k = class_of(c, "Assembly-CSharp", "Last.Battle", "BattleController"), bc = find_object(c, k);
    int failed = 1, next = how == 2 ? 7 : 11;          /* BattleState: WinWait, Escape */
    void *a[1] = { &next };
    /* the result of the battle as well: without one the scene waits for ever */
    uint64_t kp = class_of(c, "Assembly-CSharp", "Last.Battle", "BattlePlugManager"), pm = invoke(c, method_of(c, kp, "Instance", 0), 0, NULL, NULL);
    uint64_t ej = pm ? invoke(c, method_of(c, class_of_object(c, pm), "get_BattleEndJugment", 0), pm, NULL, NULL) : 0;
    if (ej) {
        API(class_get_field_from_name); API(field_get_offset);
        uint64_t fr = w64_call(c, f_class_get_field_from_name, 2, class_of_object(c, ej), (uint64_t)(uintptr_t)"resultType");
        if (fr) wr32(ej + (uint32_t)w64_call(c, f_field_get_offset, 1, fr), how == 2 ? 1 : 3);
    }
    if (bc) invoke(c, method_of(c, k, "StateChange", 1), bc, a, &failed);
    w64_log("[tour] %s: %s%s", how == 2 ? "win" : "flee", failed ? "REFUSED" : "asked", ej ? "" : " (no result object)");
}
/* Runs a scene of the story by the name of its script (they come with the maps that use them), as the map's own events do.
 * 1 = running; 0 = not now (another script is running) or the map has no such script. */
static int run_event(CPU *c, const char *name, int last_try)
{
    API(string_new); API(gchandle_new);
    uint64_t ep = event_procedure(c), act = ep ? invoke(c, method_of(c, class_of_object(c, ep), "CreateActionScript", 0), ep, NULL, NULL) : 0, box = 0;
    int failed = 1; uint8_t yes = 1;
    if (act) {
        w64_call(c, f_gchandle_new, 2, act, 0ull);
        void *a[3] = { (void *)(uintptr_t)w64_call(c, f_string_new, 1, (uint64_t)(uintptr_t)name), &yes, &yes };
        box = invoke(c, method_of(c, class_of_object(c, act), "RunScript", 3), act, a, &failed);
    }
    int ok = !failed && box && *(uint8_t *)(uintptr_t)(box + 16);
    if (ok || failed || last_try) w64_log("[tour] event %s: %s", name, failed ? "REFUSED" : ok ? "asked" : "NOT THERE");
    return ok || failed;
}
/* Leaves every enemy with one point of life: the next blow wins the battle in the game's own way, with the fall of the
 * boss, its next shape and the scene that follows. While it is on, the enemies that appear later as well. */
static volatile int g_weak;
void w64_tour_weak(int on) { g_weak = on; }
static void weaken(CPU *c)
{
    static int wait, last;
    if (wait-- > 0) return;
    wait = 60;
    uint64_t kp = class_of(c, "Assembly-CSharp", "Last.Battle", "BattlePlugManager"), pm = invoke(c, method_of(c, kp, "Instance", 0), 0, NULL, NULL);
    uint64_t units = pm ? invoke(c, method_of(c, kp, "GetEnemyUnits", 0), pm, NULL, NULL) : 0;
    int n = units ? (int)rd32(units + 24) : 0, done = 0, one = 1;
    void *v[1] = { &one };
    for (int i = 0; i < n && i < 32; i++) {
        uint64_t u = rd64(units + 32 + 8 * (uint64_t)i);
        uint64_t info = u ? invoke(c, method_of(c, class_of_object(c, u), "get_BattleUnitDataInfo", 0), u, NULL, NULL) : 0;
        uint64_t par = info ? invoke(c, method_of(c, class_of_object(c, info), "get_Parameter", 0), info, NULL, NULL) : 0;
        uint64_t box = par ? invoke(c, method_of(c, class_of_object(c, par), "get_CurrentHP", 0), par, NULL, NULL) : 0;
        if (!box || (int)rd32(box + 16) <= 1) continue;
        int failed = 1;
        invoke(c, method_of(c, class_of_object(c, par), "set_CurrentHP", 1), par, v, &failed);
        done += !failed;
    }
    if (done || n != last) w64_log("[tour] %d enemies, %d left with one point of life", n, done);
    last = n;
}
static void change_state(CPU *c, int state)
{
    uint64_t mg = find_object(c, class_of(c, "Assembly-CSharp", "", "MainGame")); int failed = 1;
    void *a[2] = { &state, NULL };
    if (mg && state == 14) {           /* to the title, which waits for the dark screen the game's own menu asks for */
        uint64_t fm = find_object(c, class_of(c, "Assembly-CSharp", "System.Fade", "FadeManager"));
        float t = 0.2f, black[5] = { 0, 0, 0, 1, 0 };          /* a colour, or "no colour": the last word is hasValue */
        void *f[2] = { &t, black };
        if (fm) invoke(c, method_of(c, class_of_object(c, fm), "FadeOut", 2), fm, f, &failed);
    }
    if (mg) invoke(c, method_of(c, class_of_object(c, mg), "ChangeState", 2), mg, a, &failed);
    w64_log("[tour] change to state %d: %s", state, failed ? "REFUSED" : "asked");
}
/* The battle's own state (BattleController.BattleState), logged when it changes. */
static void battle_state(CPU *c, int in_battle)
{
    static uint64_t bc; static int last = -1, wait;
    if (!in_battle) { if (bc) { bc = 0; last = -1; w64_log("[tour] battle over"); } return; }
    if (!bc) {
        if (wait-- > 0) return;
        wait = 5;
        bc = find_object(c, class_of(c, "Assembly-CSharp", "Last.Battle", "BattleController"));
        if (!bc) return;
    }
    uint64_t sm = field(c, bc, "stateMachine"), box = sm ? invoke(c, method_of(c, class_of_object(c, sm), "get_Current", 0), sm, NULL, NULL) : 0;
    int v = box ? (int)rd32(box + 16) : -1;
    if (v != last) { w64_log("[tour] battle %d", v); last = v; }
}
/* Called each time the main thread looks for messages: once per frame. */
void w64_tour_poll(CPU *c)
{
    static uint64_t main_thread; static int last = -2, inside;
    if (!main_thread) main_thread = w64_thread_id();
    if (w64_thread_id() != main_thread || inside || !api("il2cpp_domain_get")) return;
    static int warm; if (warm < 300) { warm++; return; }          /* the engine has started by then */
    inside = 1;
    int s = game_state(c);
    if (s != last) { w64_log("[tour] state %d", s); last = s; }
    battle_state(c, s == 13);
    if (g_weak && s == 13) weaken(c);
    int m = g_want_map, f = g_want_fight;
    if (m >= 0 && s >= 0) { g_want_map = -1; go_to_map(c, m, g_want_point); }
    if (f >= 0 && s >= 0) { g_want_fight = -1; start_fight(c, f); }
    if (g_want_flee) { int how = g_want_flee; g_want_flee = 0; end_battle(c, how); }
    if (g_event_ready && s == 3) {
        static int tries;
        if (run_event(c, g_want_event, tries > 120) || tries > 120) { g_event_ready = 0; tries = 0; } else tries++;
    }
    if (g_want_state >= 0 && s >= 0) { int w = g_want_state; g_want_state = -1; change_state(c, w); }
    inside = 0;
}
#endif
