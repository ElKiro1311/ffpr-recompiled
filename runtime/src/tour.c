/* Map tour, for tests only (nothing is compiled without W64_TOUR; the app never has it). From its own main
 * thread, the game is asked to go to a map in the same way a door does, and each change of state is logged.
 *   map:<map>:<point>      go to that map                       ([input] commands, user32.c)
 *   flee:                  leave the battle
 *   weak:1                 from now on the enemies have one point of life (weak:0 = no more)
 *   fight:<monster party>  start that battle (needs W64_TOUR_PARTY=<GetData<MonsterParty>>:<its MethodInfo slot>)
 *   peek:<address>[>offset...][*count]  log memory as 8-byte words (hexadecimal); each '>' follows the pointer found there
 *   find:<address>[>offset...][*max]    log where the 8-byte word of that address is found again (the objects of a class)
 *   group:<name>           put the characters of that part of the story on the map (ev_e_0087), before its scene
 *   where:                 log the script under way: its name, the instruction it is at and those of its puppets */
#define _GNU_SOURCE
#include "w64.h"
#ifdef W64_TOUR
#include "managed.h"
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
/* Puts the characters of a part of the story on the map, as the instruction SetEntities does. */
static char g_want_group[64]; static volatile int g_group_ready;
void w64_tour_group(const char *name) { snprintf(g_want_group, sizeof g_want_group, "%s", name); g_group_ready = 1; }
static void set_group(CPU *c, const char *name)
{
    API(string_new);
    uint64_t in = find_object(c, class_of(c, "Assembly-CSharp", "Last.Interpreter", "Integrator"));
    uint64_t ma = in ? invoke(c, method_of(c, class_of_object(c, in), "get_mapAccessor", 0), in, NULL, NULL) : 0, k = class_of_object(c, ma);
    uint64_t m = method_of(c, k, "SetEventEntityGroup", 1);
    if (!m) m = method_of(c, k, "Last.Map.IMapAccessor.SetEventEntityGroup", 1);
    void *a[1] = { (void *)(uintptr_t)w64_call(c, f_string_new, 1, PTR(name)) };
    int failed = 1;
    if (ma) invoke(c, m, ma, a, &failed);
    w64_log("[tour] group %s: %s", name, failed ? "REFUSED" : "asked");
}
/* Where the script under way is: the main core's instruction (with its operands) and those of the puppets still moving. */
static volatile int g_want_where;
void w64_tour_where(void) { g_want_where = 1; }
static size_t put_text(char *b, size_t o, size_t max, uint64_t s)
{
    int n = s ? (int)rd32(s + 16) : 0;
    for (int i = 0; i < n && i < 40 && o + 4 < max; i++) {
        unsigned u = *(uint16_t *)(uintptr_t)(s + 20 + 2 * (uint64_t)i);
        if (u < 0x80) b[o++] = (char)u;
        else if (u < 0x800) { b[o++] = (char)(0xC0 | u >> 6); b[o++] = (char)(0x80 | (u & 63)); }
        else { b[o++] = (char)(0xE0 | u >> 12); b[o++] = (char)(0x80 | (u >> 6 & 63)); b[o++] = (char)(0x80 | (u & 63)); }
    }
    b[o] = 0;
    return o;
}
static void where(CPU *c)
{
    char b[900]; size_t o = 0;
    uint64_t in = find_object(c, class_of(c, "Assembly-CSharp", "Last.Interpreter", "Integrator")), cores = in ? field(c, in, "cores") : 0;
    if (!cores) { w64_log("[where] no interpreter"); return; }
    o = put_text(b, o, sizeof b, rd64(in + 0x40));
    o += (size_t)snprintf(b + o, sizeof b - o, " working %d message %d map %d end %d paused %d", rd8(in + 0x18), rd8(in + 0x19), rd8(in + 0x1A), (int)rd32(in + 0x78), rd8(in + 0xD8));
    int n = (int)rd32(cores + 24), shown = 0;
    for (int i = 0; i < n && i < 43 && o < sizeof b - 220; i++) {
        uint64_t k = rd64(cores + 32 + 8 * (uint64_t)i), sr = k ? rd64(k + 0x20) : 0, pc = k ? rd64(k + 0x18) : 0, ins = k ? rd64(k + 0x48) : 0;
        int st = sr ? (int)rd32(sr + 0x10) : -1;
        if (i && (st == 0 || st == 4 || shown >= 5)) continue;
        shown++;
        o += (size_t)snprintf(b + o, sizeof b - o, " | %d s%d @%d ", i, st, pc ? (int)rd32(pc + 0x10) : -1);
        if (!ins) continue;
        o = put_text(b, o, sizeof b - 120, rd64(ins + 0x18));
        uint64_t op = rd64(ins + 0x20), v = op ? rd64(op + 0x10) : 0;
        for (int j = 0; v && j < 4 && j < (int)rd32(v + 24); j++) o += (size_t)snprintf(b + o, sizeof b - o, " %d", (int)rd32(v + 32 + 4 * (uint64_t)j));
        v = op ? rd64(op + 0x18) : 0;
        if (v && rd32(v + 24)) { double d; uint64_t r = rd64(v + 32); memcpy(&d, &r, 8); if (d) o += (size_t)snprintf(b + o, sizeof b - o, " %g", d); }
        v = op ? rd64(op + 0x20) : 0;
        if (v && rd32(v + 24) && rd64(v + 32)) { b[o++] = ' '; o = put_text(b, o, sizeof b - 120, rd64(v + 32)); }
    }
    w64_log("[where] %s", b);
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
    if (g_group_ready && s == 3) { g_group_ready = 0; set_group(c, g_want_group); }
    if (g_want_where) { g_want_where = 0; where(c); }
    if (g_want_state >= 0 && s >= 0) { int w = g_want_state; g_want_state = -1; change_state(c, w); }
    inside = 0;
}
#endif
