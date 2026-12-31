/* The second screen (consoles with two, such as the AYN Thor): what the panel of the app draws there.
 * A few times a second, from the game's own main thread, the game is asked for the party, the money, the place, the
 * battle and the position on the map, and the answer is left as JSON. The picture of the map is the one that the game
 * makes of the whole place for its own map screen (MapScreenShotProcedure); the world's, the drawing of its map menu.
 * Nothing is done while no panel asks. The six games share every class used here. */
#define _GNU_SOURCE
#include "managed.h"
#include <math.h>
#include <pthread.h>
#include <stdarg.h>

/* ---- what the panel sees (any thread): the moment (0) and the items (1), as JSON, and the picture of the map ---- */
#define JSON_MAX (160 << 10)
typedef struct { char b[JSON_MAX]; size_t n; unsigned seq; } text_t;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static text_t g_out[2];
static struct { int id, w, h; uint32_t *px; } g_pic;         /* 0xAARRGGBB, from the top */
static char g_do[16][48]; static int g_ndo;
static volatile int g_want;                                  /* 1 = there is a panel; 2 = it shows the items */

void w64_deck_want(int want)
{
    pthread_mutex_lock(&g_mu);
    if (!g_want) g_out[0].n = g_out[1].n = 0;                /* (nothing is better than the last answer from before the panel was away) */
    pthread_mutex_unlock(&g_mu);
    g_want = want;
}
void w64_deck_do(const char *what)
{
    pthread_mutex_lock(&g_mu);
    if (g_ndo < 16) snprintf(g_do[g_ndo++], sizeof g_do[0], "%s", what);
    pthread_mutex_unlock(&g_mu);
}
/* The last answer, if it is not the one numbered *seq: its length, 0 = nothing new. */
size_t w64_deck_json(int which, unsigned *seq, char *to, size_t cap)
{
    size_t n = 0;
    pthread_mutex_lock(&g_mu);
    if (*seq != g_out[which].seq && g_out[which].n <= cap) { memcpy(to, g_out[which].b, n = g_out[which].n); *seq = g_out[which].seq; }
    pthread_mutex_unlock(&g_mu);
    return n;
}
/* Picture <id> as 16-bit pixels (RGB 565), w x h: 0 = another one has taken its place. */
int w64_deck_picture(int id, int w, int h, uint16_t *to, size_t stride)
{
    pthread_mutex_lock(&g_mu);
    int ok = g_pic.px && g_pic.id == id && g_pic.w == w && g_pic.h == h;
    for (int y = 0; ok && y < h; y++, to = (uint16_t *)((char *)to + stride)) {
        const uint32_t *s = g_pic.px + (size_t)y * (size_t)w;
        for (int x = 0; x < w; x++) to[x] = (uint16_t)((s[x] >> 8 & 0xF800) | (s[x] >> 5 & 0x7E0) | (s[x] >> 3 & 0x1F));
    }
    pthread_mutex_unlock(&g_mu);
    return ok;
}

/* ---- calls by name (the game's main thread). Methods and fields are looked up once per class. ---- */
static CPU *C;
typedef struct { uint64_t k, v; const char *name; int n; } seen_t;
static seen_t *seen(uint64_t klass, const char *name, int n)
{
    static seen_t t[2048];
    unsigned h = (unsigned)((klass >> 4) * 31 + PTR(name) * 7 + (unsigned)n) & 2047;
    for (int i = 0; i < 2047 && t[h].k; i++, h = (h + 1) & 2047) if (t[h].k == klass && t[h].n == n && t[h].name == name) return &t[h];
    if (!t[h].k) t[h].v = ~0ull;
    t[h].k = klass; t[h].n = n; t[h].name = name;
    return &t[h];
}
static uint64_t method(uint64_t klass, const char *name, int n)
{
    if (!klass) return 0;
    seen_t *s = seen(klass, name, n);
    return s->v == ~0ull ? s->v = method_of(C, klass, name, n) : s->v;
}
static uint64_t fld(uint64_t obj, const char *name)
{
    if (!obj) return 0;
    seen_t *s = seen(rd64(obj), name, -1);
    if (s->v == ~0ull) {
        API(class_get_field_from_name); API(field_get_offset);
        uint64_t f = w64_call(C, f_class_get_field_from_name, 2, rd64(obj), PTR(name));
        s->v = f ? (uint32_t)w64_call(C, f_field_get_offset, 1, f) : 0;
        if (!f) w64_log("[deck] no field %s", name);
    }
    return s->v ? rd64(obj + s->v) : 0;
}
static uint64_t call(uint64_t obj, const char *name, int n, void **args) { return obj ? invoke(C, method(rd64(obj), name, n), obj, args, NULL) : 0; }
static uint64_t get(uint64_t obj, const char *name) { return call(obj, name, 0, NULL); }
/* Straight to the code, without the net for exceptions nor a box for the answer: plain getters only. */
static uint64_t quick(uint64_t obj, const char *name)
{
    uint64_t m = obj ? method(rd64(obj), name, 0) : 0;
    C->xmm[0].u64[0] = 0;
    return m ? w64_call(C, rd64(m), 2, obj, m) : 0;
}
static int num(uint64_t obj, const char *name) { return (int)quick(obj, name); }
static int flag(uint64_t obj, const char *name) { return (uint8_t)quick(obj, name); }
static float real(uint64_t obj, const char *name) { quick(obj, name); return C->xmm[0].f32[0]; }
static int open_num(uint64_t box) { return box ? (int)rd32(box + 16) : 0; }
static uint64_t class_named(const char *ns, const char *name)
{
    uint64_t k = class_of(C, "Assembly-CSharp", ns, name);
    return k ? k : class_of(C, "Assembly-CSharp-firstpass", ns, name);
}
static uint64_t ask(const char *ns, const char *name, const char *m, int n, void **args)
{
    static struct { const char *name; uint64_t k; } c[32];
    for (int i = 0; i < 32; i++) {
        if (!c[i].name) { c[i].k = class_named(ns, name); if (!c[i].k) return 0; c[i].name = name; }
        if (c[i].name == name) return invoke(C, method(c[i].k, m, n), 0, args, NULL);
    }
    return 0;
}
/* The method with n parameters of which number at, from 0, is of that type (the count does not tell them apart). */
static uint64_t method_with(uint64_t klass, const char *name, int n, int at, const char *type)
{
    API(class_get_methods); API(method_get_name); API(method_get_param_count); API(method_get_param); API(type_get_name); API(free);
    uint64_t it = 0, m;
    while ((m = w64_call(C, f_class_get_methods, 2, klass, PTR(&it)))) {
        if ((int)w64_call(C, f_method_get_param_count, 1, m) != n || strcmp((const char *)(uintptr_t)w64_call(C, f_method_get_name, 1, m), name)) continue;
        uint64_t t = w64_call(C, f_type_get_name, 1, w64_call(C, f_method_get_param, 2, m, (uint64_t)at));
        int same = t && !strcmp((const char *)(uintptr_t)t, type);
        if (t) w64_call(C, f_free, 1, t);
        if (same) return m;
    }
    return 0;
}
/* A List<T>: its array and how many are used. */
static int list(uint64_t l, uint64_t *items)
{
    *items = fld(l, "_items");
    return *items ? (int)(uint32_t)fld(l, "_size") : 0;
}
static uint64_t at(uint64_t items, int i) { return rd64(items + 32 + 8 * (uint64_t)i); }

/* ---- JSON ---- */
static text_t g_now, g_slow, g_bag, *O;
static void __attribute__((format(printf, 1, 2))) put(const char *f, ...)
{
    va_list a; va_start(a, f);
    int k = vsnprintf(O->b + O->n, JSON_MAX - O->n, f, a);
    va_end(a);
    if (k > 0) O->n = O->n + (size_t)k < JSON_MAX ? O->n + (size_t)k : JSON_MAX - 1;
}
static void publish(int which, const text_t *t)
{
    pthread_mutex_lock(&g_mu);
    if (t->n != g_out[which].n || memcmp(t->b, g_out[which].b, t->n)) { memcpy(g_out[which].b, t->b, t->n); g_out[which].n = t->n; g_out[which].seq++; }
    pthread_mutex_unlock(&g_mu);
}
/* A text of the game, without the marks of its icons (<IC_SWORD>...). */
static void text(uint64_t s)
{
    int n = s ? (int)rd32(s + 16) : 0, mark = 0;
    const uint16_t *w = (const uint16_t *)(uintptr_t)(s + 20);
    put("\"");
    for (int i = 0; i < n && i < 400; i++) {
        unsigned ch = w[i];
        if (ch == '<') mark = 1;
        if (mark) { mark = ch != '>'; continue; }
        if (ch >= 0xD800 && ch < 0xDC00 && i + 1 < n) ch = 0x10000 + ((ch - 0xD800) << 10) + (w[++i] - 0xDC00u);
        if (ch == '"' || ch == '\\') put("\\%c", (char)ch);
        else if (ch < 32) put(" ");
        else if (ch < 0x80) put("%c", (char)ch);
        else if (ch < 0x800) put("%c%c", (char)(0xC0 | ch >> 6), (char)(0x80 | (ch & 63)));
        else if (ch < 0x10000) put("%c%c%c", (char)(0xE0 | ch >> 12), (char)(0x80 | (ch >> 6 & 63)), (char)(0x80 | (ch & 63)));
        else put("%c%c%c%c", (char)(0xF0 | ch >> 18), (char)(0x80 | (ch >> 12 & 63)), (char)(0x80 | (ch >> 6 & 63)), (char)(0x80 | (ch & 63)));
    }
    put("\"");
}
/* Texts that do not change, already in JSON: the game takes its time with each. Forgotten when the player may have
 * changed the language. */
static struct { uint64_t key; char *s; } g_said[2048]; static int g_nsaid;
static void forget(void)
{
    for (int i = 0; i < 2048; i++) { free(g_said[i].s); g_said[i].s = NULL; g_said[i].key = 0; }
    g_nsaid = 0;
}
static char **said(uint64_t key)
{
    if (g_nsaid > 1536) forget();
    unsigned h = (unsigned)(key * 0x9E3779B97F4A7C15ull >> 53);
    while (g_said[h].key && g_said[h].key != key) h = (h + 1) & 2047;
    if (!g_said[h].key) { g_said[h].key = key; g_nsaid++; }
    return &g_said[h].s;
}
static void keep_text(char **s, size_t from) { O->b[O->n] = 0; *s = strdup(O->b + from); }
static void message(uint64_t key)                             /* the text of a key of the game */
{
    uint64_t h = 1469598103934665603ull;
    int n = key ? (int)rd32(key + 16) : 0;
    if (!n) { put("\"\""); return; }
    for (int i = 0; i < n; i++) h = (h ^ rd16(key + 20 + 2 * (uint64_t)i)) * 1099511628211ull;
    char **s = said(h | 1);
    if (!*s) {
        uint8_t yes = 1; size_t from = O->n;
        void *a[2] = { (void *)(uintptr_t)key, &yes };
        text(call(ask("Last.Management", "MessageManager", "get_Instance", 0, NULL), "GetMessage", 2, a));
        keep_text(s, from);
    } else put("%s", *s);
}
/* The game's own words for what the panel shows (HP is VIT in one game and PV in another), in its language. */
static void say(const char *name)                              /* a text of the menus of the game, by the name that the six share */
{
    API(string_new);
    char **s = said(PTR(name) << 8 | 3);
    if (!*s) {
        size_t from = O->n; void *a[1] = { (void *)(uintptr_t)w64_call(C, f_string_new, 1, PTR(name)) };
        text(call(ask("Last.Management", "MessageManager", "get_Instance", 0, NULL), "GetMessageByMessageConclusion", 1, a));
        keep_text(s, from);
    } else put("%s", *s);
}
static void words(void)
{
    static const char *w[][2] = { { "lv", "MENU_PARAMETER_LV" }, { "hp", "MENU_PARAMETER_HP" }, { "mp", "MENU_PARAMETER_MP" }, { "gil", "MENU_TOP_GILL" }, { "keys", "MENU_ITEM_IMPORTANT_OBJECT" },
        { "x0", "CS_GAME_BOOSTER_ITEMS_00_04" }, { "x0.5", "CS_GAME_BOOSTER_ITEMS_00_05" }, { "x1", "CS_GAME_BOOSTER_ITEMS_00_06" }, { "x2", "CS_GAME_BOOSTER_ITEMS_00_07" }, { "x4", "CS_GAME_BOOSTER_ITEMS_00_08" } };
    put(",\"words\":{");
    for (int i = 0; i < (int)(sizeof w / sizeof w[0]); i++) { put("%s\"%s\":", i ? "," : "", w[i][0]); say(w[i][1]); }
    put("}");
}

/* ---- the party and the enemies ---- */
static void life(uint64_t par)
{
    put("\"lv\":%d,\"hp\":%d,\"mhp\":%d,\"mp\":%d,\"mmp\":%d", num(par, "ConfirmedLevel"), num(par, "get_CurrentHP"),
        num(par, "ConfirmedMaxHp"), num(par, "get_CurrentMP"), num(par, "ConfirmedMaxMp"));
    uint64_t it; int n = list(quick(par, "ConfirmedConditionList"), &it), k = 0;
    put(",\"st\":[");
    for (int i = 0; i < n && i < 24; i++) {
        uint64_t name = quick(at(it, i), "get_MesIdName");
        if (!name || rd32(name + 16) < 3) continue;
        size_t from = O->n, text;
        if (k) put(",");
        text = O->n;
        message(name);
        if (O->n == text + 2) O->n = from; else k++;          /* (some have no name: they are not for the player) */
    }
    put("]");
}
/* Magic in uses per level (FF I and III): what is left and what there is, levels 1 to 8. */
static void uses(uint64_t par)
{
    uint64_t d = quick(par, "get_CurrentMpCountList"), e = fld(d, "entries"), m = method(rd64(par), "ConfirmedMaxMpCount", 1);
    int n = d && e ? (int)(uint32_t)fld(d, "count") : 0, left[9] = { 0 }, most[9], any = 0;
    if (!n || !m) return;
    for (int i = 0; i < n; i++) {                             /* { hash, next, key, value } */
        uint64_t x = e + 32 + 16 * (uint64_t)i;
        if ((int)rd32(x) >= 0 && rd32(x + 8) - 1 < 8) left[rd32(x + 8)] = (int)rd32(x + 12);
    }
    for (int l = 1; l <= 8; l++) any |= most[l] = (int)w64_call(C, rd64(m), 3, par, (uint64_t)l, m);
    if (!any) return;
    put(",\"use\":[");
    for (int l = 1; l <= 8; l++) put("%s%d,%d", l > 1 ? "," : "", left[l], most[l]);
    put("]");
}
/* WHY: a battle has values of its own for each one of the party, and the game only writes them back when it is over. */
static uint64_t fighter(uint64_t units, int id)
{
    for (int i = 0, n = units ? (int)rd32(units + 24) : 0; i < n && i < 8; i++) {
        uint64_t u = at(units, i);
        if (num(quick(u, "get_ownedCharacterData"), "get_Id") == id) return quick(quick(u, "get_BattleUnitDataInfo"), "get_Parameter");
    }
    return 0;
}
/* Who is in the party (the game's own questions, GetMemberIndexList and GetMemberData, take some milliseconds). */
static void party(uint64_t ud, int fights)
{
    uint64_t units = fights ? get(ask("Last.Battle", "BattlePlugManager", "Instance", 0, NULL), "GetPlayerUnits") : 0;
    uint64_t places, people; int n = list(quick(ud, "get_corpsList"), &places), all = list(quick(ud, "get_OwnedCharacterList"), &people), k = 0;
    put(",\"party\":[");
    for (int i = 0; i < n && i < 8; i++) {
        int id = num(at(places, i), "get_CharacterId");
        uint64_t m = 0, par;
        for (int j = 0; id && j < all && !m; j++) if (num(at(people, j), "get_Id") == id) m = at(people, j);
        if (!(par = quick(m, "get_Parameter"))) continue;
        uint64_t now = fighter(units, id);
        if (now) par = now;
        put("%s{\"n\":", k++ ? "," : "");
        text(quick(m, "get_Name"));
        put(",\"id\":%d,\"job\":%d,", id, num(m, "get_JobId"));
        life(par);
        uses(par);
        put("}");
    }
    put("]");
}
/* The enemies of this moment, and which of them are not told of. One that is not on the field yet, or not any more, stands among the others with all its HP;
 * the game leaves it out of its own list of enemies, and so do we, by the same question. A beaten one is left out there too, but we keep it: its HP says it. */
static uint64_t g_arr; static uint8_t g_unseen[16];
static void look(uint64_t battle)
{
    /* WHY: the last of the six has a question of its own for its list; the others ask whether the enemy can be a target. */
    static const char *const question[] = { "IsNotTargetingForUi", "IsNotTargeting" };
    static uint64_t m; static int tried;
    uint64_t k = tried ? 0 : class_named("Last.Battle", "BattleUtility");
    for (int i = 0; k && !m && i < 2; i++) m = method_with(k, question[i], 1, 0, "Last.Battle.BattleUnitData");
    if (!tried && !m) w64_log("[deck] who is on the field is not known: all the enemies are told");
    tried = 1;
    g_arr = get(battle, "GetEnemyUnits");
    for (int i = 0, n = g_arr ? (int)rd32(g_arr + 24) : 0; i < n && i < 16; i++) {
        uint64_t u = at(g_arr, i), box = 0;
        void *a[1] = { (void *)(uintptr_t)u };
        if (m && num(quick(quick(u, "get_BattleUnitDataInfo"), "get_Parameter"), "get_CurrentHP") > 0) box = invoke(C, m, 0, a, NULL);
        g_unseen[i] = box && *(uint8_t *)(uintptr_t)(box + 16);
    }
}
static void foes(void)
{
    look(ask("Last.Battle", "BattlePlugManager", "Instance", 0, NULL));
    uint64_t arr = g_arr;
    int n = arr ? (int)rd32(arr + 24) : 0, k = 0;
    put(",\"foes\":[");
    for (int i = 0; i < n && i < 16; i++) {
        uint64_t u = at(arr, i), par = quick(quick(u, "get_BattleUnitDataInfo"), "get_Parameter");
        if (!par || g_unseen[i]) continue;
        put("%s{\"n\":", k++ ? "," : "");
        message(quick(quick(u, "get_MonsterMaster"), "get_MesIdName"));
        put(",");
        life(par);
        put("}");
    }
    put("]");
}

/* ---- the items: names and descriptions come a few at a time ---- */
static int items(uint64_t ud, const char *key, const char *how)
{
    uint64_t it; int n = list(get(ud, how), &it), k = 0, fresh = 0;
    put("\"%s\":[", key);
    for (int i = 0; i < n && i < 400; i++) {
        uint64_t o = at(it, i);
        int count = num(o, "get_Count"), id = num(o, "get_ContentId");
        if (count <= 0 || flag(o, "get_IsRemoveItem")) continue;      /* ("bare hands", "nothing": the empty slots) */
        char **s = said((uint64_t)id << 8 | 0x5500000000000002ull);
        if (!*s && fresh++ >= 12) continue;
        put("%s{", k++ ? "," : "");
        if (!*s) {
            size_t from = O->n;
            put("\"n\":"); text(get(o, "get_Name"));
            put(",\"d\":"); text(get(o, "get_Deiscription"));
            keep_text(s, from);
        } else put("%s", *s);
        put(",\"c\":%d,\"t\":%d,\"e\":%d}", count, num(o, "get_TypeId"), num(o, "get_EquipCount"));
    }
    put("]");
    return fresh > 12;                                        /* some are still to come */
}

/* ---- the map ---- */
static int place(uint64_t comp, float to[3])
{
    uint64_t box = get(quick(comp, "get_transform"), "get_position");
    if (box) memcpy(to, (void *)(uintptr_t)(box + 16), 12);
    return box != 0;
}
static void move(uint64_t comp, const float to[3]) { void *a[1] = { (void *)(uintptr_t)to }; call(quick(comp, "get_transform"), "set_position", 1, a); }

/* A colour, see-through or not, on the blue of the panel. */
static uint32_t on_blue(unsigned r, unsigned g, unsigned b, unsigned a)
{
    return 0xFF000000u | (r * a + 12 * (255 - a)) / 255 << 16 | (g * a + 18 * (255 - a)) / 255 << 8 | (b * a + 84 * (255 - a)) / 255;
}
static uint64_t unity(const char *name) { return class_of(C, "UnityEngine.CoreModule", "UnityEngine", name); }

/* Reads a part of what is drawn on a target (x, y from below, as Unity counts) and keeps it as the picture of the map.
 * Its number, 0 = not possible. A SPRITE lets the ground through. A picture taken EARLY may be of a screen that is still
 * empty. One taken AGAIN only takes the place of the first if the panel would show a difference. */
enum { SPRITE = 1, EARLY = 2, AGAIN = 4 };
static int keep(uint64_t rt, float x, float y, int w, int h, int how)
{
    API(object_new);
    static int id; static uint64_t kr, kt, ko, create;
    if (!kr) { kr = unity("RenderTexture"); kt = unity("Texture2D"); ko = unity("Object"); create = method_with(kt, ".ctor", 4, 2, "UnityEngine.TextureFormat"); }
    uint64_t t = rt && w > 0 && h > 0 && create ? w64_call(C, f_object_new, 1, kt) : 0, was, box;
    if (!t) { w64_log("[deck] picture %dx%d: not read", w, h); return 0; }
    int rgba = 4, zero = 0; uint8_t no = 0; float part[4] = { x, y, (float)w, (float)h };
    void *make[4] = { &w, &h, &rgba, &no }, *to[1] = { (void *)(uintptr_t)rt }, *read[4] = { part, &zero, &zero, &no }, *level[1] = { &zero }, *self[1] = { (void *)(uintptr_t)t }, *back[1];
    invoke(C, create, t, make, NULL);
    was = invoke(C, method(kr, "get_active", 0), 0, NULL, NULL);
    back[0] = (void *)(uintptr_t)was;
    invoke(C, method(kr, "set_active", 1), 0, to, NULL);
    invoke(C, method(kt, "ReadPixels", 4), t, read, NULL);
    invoke(C, method(kr, "set_active", 1), 0, back, NULL);
    box = call(t, "GetWritableImageData", 1, level);
    const uint8_t *s = box ? (const uint8_t *)(uintptr_t)rd64(box + 16) : NULL;
    uint32_t *px = s ? malloc((size_t)w * (size_t)h * 4) : NULL;
    for (int row = h - 1; px && row >= 0; row--)
        for (uint32_t *d = px + (size_t)row * (size_t)w, *e = d + w; d < e; d++, s += 4) *d = on_blue(s[0], s[1], s[2], how & SPRITE ? s[3] : 255);
    invoke(C, method(ko, "Destroy", 1), 0, self, NULL);
    if (!px) return 0;
    size_t i = 1, n = (size_t)w * (size_t)h;
    if (how & (SPRITE | EARLY)) {                             /* one colour all over: the drawing has not reached the graphics memory yet */
        while (i < n && px[i] == px[0]) i++;
        if (i == n) { free(px); return 0; }
    }
    if (how & AGAIN && g_pic.w == w && g_pic.h == h) {        /* (only the bits that are left in RGB_565 count) */
        for (i = 0; i < n && !((px[i] ^ g_pic.px[i]) & 0xF8FCF8); ) i++;
        if (i == n) { free(px); return g_pic.id; }
    }
    pthread_mutex_lock(&g_mu);
    free(g_pic.px);
    g_pic.px = px; g_pic.w = w; g_pic.h = h; g_pic.id = ++id;
    pthread_mutex_unlock(&g_mu);
    return id;
}
/* The whole place, as the game takes it for its map screen: both cameras to the middle, the shot, and back. */
static int shoot(uint64_t fc, int w, int h, int how)
{
    uint64_t cams = ask("Last.Camera", "CommonCamera", "get_Instance", 0, NULL);
    uint64_t field_cam = get(cams, "get_CameraFieldMain"), tiles = get(cams, "get_CameraFieldTileMap"), mini = get(cams, "get_CameraFieldMinimapRT");
    uint64_t box = ask("", "MapUtility", "GetAspect", 0, NULL), rt;
    float aspect = 0, high = 2 * real(tiles, "get_orthographicSize");
    float p0[3], p1[3], p2[3], zero[3] = { 0, 0, 0 };
    if (box) memcpy(&aspect, (void *)(uintptr_t)(box + 16), 4);
    if (!field_cam || !mini || !(aspect > 0) || !(high > 0) || !place(field_cam, p0) || !place(mini, p1)) return 0;
    float scale = fmaxf((float)w / (high * aspect), (float)h / high), full = scale * high;
    int mask = num(mini, "get_cullingMask"), loop = 0, id; uint8_t whole = 1;
    void *a[5] = { &scale, &mask, &loop, &whole, NULL };
    zero[2] = p0[2];
    move(field_cam, zero);
    if (place(tiles, p2)) move(mini, p2);
    get(fc, "UpdateVisualInstancePosition");
    rt = call(fc, "ScreenShot", 5, a);
    move(field_cam, p0);
    move(mini, p1);
    get(fc, "UpdateVisualInstancePosition");
    get(fc, "UpdateCamera");
    id = keep(rt, (float)((int)ceilf(full * aspect) / 2) - (float)w / 2, (float)((int)ceilf(full) / 2) - (float)h / 2, w, h, how);
    get(rt, "Release");
    return id;
}
/* A sprite, whose pixels are only in the graphics memory: drawn at its size on a target that can be read. */
static int keep_sprite(uint64_t sprite, int *w, int *h, int how)
{
    uint64_t tex = get(sprite, "get_texture"), box = get(sprite, "get_textureRect"), kr = unity("RenderTexture"), rt;
    int tw = num(tex, "get_width"), th = num(tex, "get_height"), id;
    float part[4];
    void *size[2] = { &tw, &th };
    if (!box || tw <= 0 || th <= 0 || tw > 4096 || th > 4096 || !(rt = invoke(C, method(kr, "GetTemporary", 2), 0, size, NULL))) return 0;
    memcpy(part, (void *)(uintptr_t)(box + 16), 16);
    void *blit[2] = { (void *)(uintptr_t)tex, (void *)(uintptr_t)rt }, *done[1] = { (void *)(uintptr_t)rt };
    invoke(C, method(unity("Graphics"), "Blit", 2), 0, blit, NULL);
    id = keep(rt, part[0], part[1], *w = (int)part[2], *h = (int)part[3], SPRITE | how);
    invoke(C, method(kr, "ReleaseTemporary", 1), 0, done, NULL);
    return id;
}
/* The drawing of the world that the game shows in a corner, with its points (GpsPoint). */
static uint64_t world(uint64_t ui) { return get(fld(fld(fld(ui, "gpsOverlay"), "gpsView"), "image"), "get_sprite"); }
/* WHY: the game counts these points on a drawing of 800 pixels, also where its picture is smaller (512 in Final Fantasy V). */
#define WORLD_DRAWING 800.0
static void towns(uint64_t ui, int w, int h)
{
    uint64_t l = fld(fld(ui, "gpsOverlay"), "gpsPointList"); int n = l ? (int)rd32(l + 24) : 0, k = 0;
    for (int i = 0; i < n && i < 200; i++) {
        uint64_t o = at(l, i), v = quick(o, "get_Pos");
        float p[2]; memcpy(p, &v, 8);
        if (!o || !flag(o, "get_IsEnable") || flag(o, "get_IsIconOff")) continue;
        put("%s[%.4f,%.4f,%d,%d,", k++ ? "," : "", (double)p[0] * w / WORLD_DRAWING, (double)p[1] * h / WORLD_DRAWING, num(o, "get_IconType"), flag(o, "get_IsTraverse"));
        message(quick(o, "get_AreaMesId"));
        put("]");
    }
}
static void map(uint64_t ud, int state)
{
    static int at_map = -1, w, h, pic, pw, ph, wait, tries, out, early;    /* early: 0 = not tried, 1 = taken before the place was shown, 2 = it is right */
    uint64_t proc = ask("Last.Map", "MapScreenShotProcedure", "get_Instance", 0, NULL), fc = fld(proc, "fieldController");
    uint64_t ui = ask("Last.Map", "MapUIManager", "get_Instance", 0, NULL), box, it, who;
    int id = num(ud, "get_CurrentMapId");
    if (!fc) return;
    if (id != at_map) { at_map = id; pic = 0; wait = 2; tries = 60; early = 0; }
    /* The place is complete while the screen is still black (GS_READY), a second before the player may move: the picture is
     * taken then, and once more as soon as the player may move, in case something has changed. Not the world's: the drawing
     * that the game holds then is still that of the last world, so its first picture waits for the player. */
    int soon = state == GS_READY && !pic && !early;
    if (soon || (state == GS_PLAYER && (!pic || early == 1) && tries && wait-- <= 0)) {
        uint64_t t0 = w64_now_ns();
        int nw = 16 * open_num(get(fc, "GetCollisionLayerWidth")), nh = 16 * open_num(get(fc, "GetCollisionLayerHeight"));
        box = get(ui, "CheckCurrentWorldMap");
        out = box && *(uint8_t *)(uintptr_t)(box + 16);
        int got = 0, gw = nw, gh = nh, again = pic ? AGAIN : 0, sized = nw > 0 && nh > 0;
        if (sized && out) got = soon ? 0 : keep_sprite(world(ui), &gw, &gh, again);
        else if (sized && nw <= 2560 && nh <= 2560) got = shoot(fc, nw, nh, soon ? EARLY : again);
        if (got) { pic = got; pw = gw; ph = gh; w = nw; h = nh; }        /* (the size of the place goes with its picture) */
        if (pic || !out || tries == 1) w64_log("[deck] map %d, %dx%d%s%s: picture %d (%dx%d) in %.1f ms", id, nw, nh, out ? ", world" : "", soon ? ", early" : "", pic, pw, ph, (double)(w64_now_ns() - t0) / 1e6);
        early = soon || (out && !got) ? 1 : 2;
        if (!soon) { wait = 5; tries--; }                     /* (the drawing of the world may still be loading: again in half a second) */
        if (!soon && !out) tries = 0;
    }
    float p[3], dir[2] = { 0, 0 };
    if (!pic || !(who = get(fc, "GetPlayerEntity")) || !place(who, p)) return;
    if ((box = get(who, "GetNormalizedDirectionVector"))) memcpy(dir, (void *)(uintptr_t)(box + 16), 8);
    float kx = (float)pw / (float)w, ky = (float)ph / (float)h, x = fmodf((float)w * 1.5f + p[0], (float)w), y = fmodf((float)h * 1.5f - p[1], (float)h);
    put(",\"map\":{\"id\":%d,\"pic\":%d,\"w\":%d,\"h\":%d,\"k\":%.3f,\"x\":%.1f,\"y\":%.1f,\"dx\":%.0f,\"dy\":%.0f,\"ic\":[", id, pic, pw, ph,
        (double)kx, (double)(x * kx), (double)(y * ky), (double)dir[0], (double)-dir[1]);
    int n = list(fld(fld(ui, "minimap"), "minimapIconPropertyList"), &it), k = 0;
    for (int i = 0; i < n && i < 64; i++) {
        uint64_t o = at(it, i);
        float q[3];
        if (!o || !flag(o, "get_Enable") || !(box = get(o, "get_Pos"))) continue;
        memcpy(q, (void *)(uintptr_t)(box + 16), 12);
        put("%s[%.0f,%.0f,%d]", k++ ? "," : "", (double)(((float)w / 2 + q[0]) * kx), (double)(((float)h / 2 - q[1]) * ky), num(o, "get_IconType"));
    }
    put("]");
    if (out) { put(",\"towns\":["); towns(ui, pw, ph); put("]"); }
    put("}");
}

/* ---- the helps that the game itself offers (its menu: Config, Boost), and in which of the six ---- */
#define IN(n) (1u << (n))
static const struct { const char *id, *name, *get, *set; unsigned in; int on_off; } k_boost[] = {
    { "encounters", "CS_GAME_BOOSTER_ITEMS_00_01", "get_IsEnableEncount", "set_IsEnableEncount", ~0u, 1 },
    { "exp", "CS_GAME_BOOSTER_ITEMS_00_02", "get_ExpRate", "set_ExpRate", IN(1) | IN(3) | IN(4) | IN(5) | IN(6), 0 },
    { "abp", "CS_GAME_BOOSTER_ITEMS_05_01", "get_AbpRate", "set_AbpRate", IN(5), 0 },
    { "job", "CS_GAME_BOOSTER_ITEMS_03_01", "get_JobProficiencyRate", "set_JobProficiencyRate", IN(3), 0 },
    { "ap", "CS_GAME_BOOSTER_ITEMS_06_01", "get_MagicLearningProficiencyRate", "set_MagicLearningProficiencyRate", IN(6), 0 },
    { "weapons", "CS_GAME_BOOSTER_ITEMS_02_01", "get_LearningProficiencyRate", "set_LearningProficiencyRate", IN(2), 0 },
    { "magic", "CS_GAME_BOOSTER_ITEMS_02_04", "get_MagicProficiencyRate", "set_MagicProficiencyRate", IN(2), 0 },
    { "growth", "CS_GAME_BOOSTER_ITEMS_02_02", "get_ParameterUpRate", "set_ParameterUpRate", IN(2), 0 },
    { "hpup", "CS_GAME_BOOSTER_ITEMS_02_03", "get_IsHpIncreaseByFightCount", "set_IsHpIncreaseByFightCount", IN(2), 1 },
    { "gil", "CS_GAME_BOOSTER_ITEMS_00_03", "get_GilRate", "set_GilRate", ~0u, 0 },
};
#define BOOSTS (int)(sizeof k_boost / sizeof k_boost[0])
static int which_game(void)                                   /* "C:\\...\\FINAL FANTASY IV.exe" */
{
    static int n;
    static const char *name[] = { " I.", " II.", " III.", " IV.", " V.", " VI." };
    for (int i = 1; !n && i < 6; i++) if (strstr(w64_exe_win(), name[i])) n = i + 1;
    return n ? n : (n = 1);
}
int w64_deck_game(void) { return which_game(); }
static void boosts(uint64_t ud)
{
    uint64_t b = quick(ud, "get_CheatSettingsData"); int k = 0;
    if (!b) return;
    put(",\"boosts\":[");
    for (int i = 0; i < BOOSTS; i++) {
        if (!(k_boost[i].in & IN(which_game()))) continue;
        put("%s[\"%s\",%d,%.2g,", k++ ? "," : "", k_boost[i].id, k_boost[i].on_off, k_boost[i].on_off ? (double)flag(b, k_boost[i].get) : (double)real(b, k_boost[i].get));
        say(k_boost[i].name);
        put("]");
    }
    put("]");
}
static void act(uint64_t ud, const char *what)                 /* "gil 2" */
{
    uint64_t b = quick(ud, "get_CheatSettingsData");
    float v = 0; char id[16] = "";
    if (sscanf(what, "%15s %f", id, &v) < 2 || !b) return;
    uint8_t on = v != 0;
    for (int i = 0; i < BOOSTS; i++) {
        void *a[1] = { k_boost[i].on_off ? (void *)&on : (void *)&v };
        if (!strcmp(id, k_boost[i].id)) call(b, k_boost[i].set, 1, a);
    }
    w64_log("[deck] %s", what);
}

#ifdef W64_TOUR
/* W64_DECK=<folder>: the panel without a panel, for tests. The answers go to deck.json and items.json, each picture to
 * map_<n>.ppm, and an order can be left in the file "do". */
static void to_files(const char *dir)
{
    static const char *name[2] = { "deck.json", "items.json" };
    static unsigned seq[2]; static int pic; static char b[JSON_MAX]; char path[300];
    FILE *f;
    for (int i = 0; i < 2; i++) {
        size_t n = w64_deck_json(i, &seq[i], b, sizeof b);
        snprintf(path, sizeof path, "%s/%s", dir, name[i]);
        if (n && (f = fopen(path, "w"))) { fwrite(b, 1, n, f); fclose(f); }
    }
    snprintf(path, sizeof path, "%s/do", dir);
    if ((f = fopen(path, "r"))) { char l[48] = ""; if (fgets(l, sizeof l, f) && l[0] > ' ') w64_deck_do(l); fclose(f); remove(path); }
    if (g_pic.id == pic) return;
    pic = g_pic.id;
    snprintf(path, sizeof path, "%s/map_%d.ppm", dir, pic);
    if (!(f = fopen(path, "wb"))) return;
    fprintf(f, "P6\n%d %d\n255\n", g_pic.w, g_pic.h);
    for (int i = 0; i < g_pic.w * g_pic.h; i++) { uint8_t t[3] = { (uint8_t)(g_pic.px[i] >> 16), (uint8_t)(g_pic.px[i] >> 8), (uint8_t)g_pic.px[i] }; fwrite(t, 1, 3, f); }
    fclose(f);
}
#endif

/* Called each time the main thread looks for messages: once per frame. */
void w64_deck_poll(CPU *c)
{
    static uint64_t main_thread; static int inside, warm, frame, last = -2, bag, loud = 60;
    static double sum, worst; static int turns;
#ifdef W64_TOUR
    static const char *dir; static int first = 1;
    if (first) { first = 0; if ((dir = getenv("W64_DECK"))) w64_deck_want(3); }
#endif
    if (!main_thread) main_thread = w64_thread_id();
    if (w64_thread_id() != main_thread || inside || !g_want) return;
    if (warm < 300) { warm += api("il2cpp_domain_get") != 0; return; }          /* the engine has started by then */
    if (frame++ % 6) return;
    inside = 1;
    C = c;
    uint64_t t0 = w64_now_ns(), t1, t2, t3, t4;
    API(gc_disable); API(gc_enable);
    w64_call(c, f_gc_disable, 0);              /* the objects that the answers bring are only held from here */
    int state = game_state(c), in = state >= GS_READY && state != GS_TITLE;
    uint64_t ud = in ? ask("Last.Management", "UserDataManager", "Instance", 0, NULL) : 0;
    if (ud) {
        char what[16][48]; int n;
        pthread_mutex_lock(&g_mu);
        memcpy(what, g_do, sizeof what); n = g_ndo; g_ndo = 0;
        pthread_mutex_unlock(&g_mu);
        for (int i = 0; i < n; i++) act(ud, what[i]);
        if (n) last = -2;
    }
    if (last == GS_MENU && state != last) forget();
    t1 = w64_now_ns();
    O = &g_slow;
    if (!ud) O->n = 0;
    else if (state != last || turns % 5 == 0) {              /* what changes slowly */
        O->n = 0;
        put(",\"place\":"); text(get(ud, "GetLocationText"));
        quick(ud, "get_PlayTime");
        double time = C->xmm[0].f64[0];
        put(",\"time\":%.0f,\"gil\":%d,\"steps\":%d", time, num(ud, "get_OwendGil"), num(ud, "get_Steps"));
        boosts(ud);
        words();
    }
    t2 = w64_now_ns();
    O = &g_now;
    O->n = 0;
    put("{\"state\":%d%.*s", state, (int)g_slow.n, g_slow.b);
    if (ud) party(ud, state == GS_BATTLE);
    if (ud && state == GS_BATTLE) foes();
    t3 = w64_now_ns();
    if (ud && state != GS_BATTLE && state != GS_MAP) map(ud, state);
    put("}");
    publish(0, O);
    t4 = w64_now_ns();
    if (ud && (g_want & 2) && --bag <= 0) {
        O = &g_bag;
        O->n = 0;
        put("{");
        int more = items(ud, "items", "GetOwnedItemsClone");
        put(",");
        more |= items(ud, "keys", "GetImportantOwnedItemsClone");
        put("}");
        publish(1, O);
        bag = more ? 1 : 10;
    } else if (!(g_want & 2)) bag = 0;
    last = state;
    w64_call(c, f_gc_enable, 0);
    double ms = (double)(w64_now_ns() - t0) / 1e6;
    sum += ms; if (ms > worst) worst = ms;
    if (ms > 4 && loud > 0) { loud--; w64_log("[deck] %.1f ms: state %.1f, slow %.1f, units %.1f, map %.1f, items %.1f (state %d)", ms, (double)(t1 - t0) / 1e6, (double)(t2 - t1) / 1e6, (double)(t3 - t2) / 1e6, (double)(t4 - t3) / 1e6, (double)(w64_now_ns() - t4) / 1e6, state); }
    if (++turns % 300 == 0) { w64_log("[deck] %.2f ms on average, %.1f at worst", sum / 300, worst); sum = worst = 0; }
#ifdef W64_TOUR
    if (dir) to_files(dir);
#endif
    inside = 0;
}
