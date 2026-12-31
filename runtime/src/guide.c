/* The guide of the second screen: how far the player has got, for Guide.java, which knows what is left to find.
 * A few times a second, from the game's own main thread: the flags of the story and of the chests (two arrays of bits) and the map,
 * the words and abilities learned, the enemies and places that any save of this player has seen, and a few things in the bag.
 * The answer is left as one JSON, only when something has changed. Nothing is done unless the player has turned the guide on. */
#define _GNU_SOURCE
#include "managed.h"
#include <pthread.h>
#include <stdarg.h>

#define JSON_MAX (32 << 10)
#define WORDS 32                                             /* of 32 flags each: all that the games use */
typedef struct { char b[JSON_MAX]; size_t n; unsigned seq; int full; } text_t;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static text_t g_out;
#define ASK_MAX 4096
#define KNOWN 256                                            /* names at a time; there are fewer places and lost chests than that */
/* What to name: "16:79" a place, area:number of its text ("80:MSG_..." where that is one of another kind); "c97:MSG_ITEM_NAME_12" what was in a chest that is
 * lost, c and its flag:text. Behind all of these "i246": whether that thing is in the bag. */
static char g_ask[ASK_MAX]; static int g_asked;
static volatile int g_want;

int w64_deck_game(void);
void w64_guide_want(int want) { g_want = want; }
void w64_guide_areas(const char *areas)
{
    pthread_mutex_lock(&g_mu);
    if (snprintf(g_ask, sizeof g_ask, "%s", areas) >= (int)sizeof g_ask) {     /* (never half a word) */
        char *cut = strrchr(g_ask, ' ');
        *(cut ? cut : g_ask) = 0;
        w64_log("[guide] too many names were asked for");
    }
    g_asked = 1;
    pthread_mutex_unlock(&g_mu);
}
/* As w64_deck_json. */
size_t w64_guide_json(unsigned *seq, char *to, size_t cap)
{
    size_t n = 0;
    pthread_mutex_lock(&g_mu);
    if (*seq != g_out.seq && g_out.n <= cap) { memcpy(to, g_out.b, n = g_out.n); *seq = g_out.seq; }
    pthread_mutex_unlock(&g_mu);
    return n;
}
static void publish(const text_t *t)
{
    pthread_mutex_lock(&g_mu);
    if (t->n != g_out.n || memcmp(t->b, g_out.b, t->n)) { memcpy(g_out.b, t->b, t->n); g_out.n = t->n; g_out.seq++; }
    pthread_mutex_unlock(&g_mu);
}

/* ---- the game's side: everything it is asked, by name. One name missing = no guide, and the log says which ---- */
static CPU *C;
static int g_off;
enum { STORE, USER, TEXTS, RECORD, MAP, AREA, MESSAGE, KEYWORDS, LEARNED, SAVED, BEATEN, EVER, BAG, WAYS };
static struct { const char *ns, *klass, *name; int n; uint64_t m; } g_way[WAYS] = {
    [STORE] = { "Last.Interpreter", "DataStorage", "get_Instance", 0, 0 }, [USER] = { "Last.Management", "UserDataManager", "Instance", 0, 0 },
    [TEXTS] = { "Last.Management", "MessageManager", "get_Instance", 0, 0 },
    [MAP] = { "Last.Management", "UserDataManager", "get_CurrentMapId", 0, 0 }, [AREA] = { "Last.Management", "UserDataManager", "get_CurrentAreaId", 0, 0 },
    [MESSAGE] = { "Last.Management", "MessageManager", "GetMessage", 2, 0 },
    [RECORD] = { "Last.Management", "PictureBookSaveManager", "Instance", 0, 0 }, [SAVED] = { "Last.Management", "PictureBookSaveManager", "get_SaveData", 0, 0 },
    [KEYWORDS] = { "Last.Management", "UserDataManager", "get_OwnedKeyWaordList", 0, 0 },      /* (spelled like this in the game) */
    [LEARNED] = { "Last.Management", "UserDataManager", "get_LearnedAbilityList", 0, 0 }, [BAG] = { "Last.Management", "UserDataManager", "SearchOwnedItem", 1, 0 },
    [BEATEN] = { "Last.Systems.Save", "PictureBookSaveData", "get_MonsterDefeats", 0, 0 }, [EVER] = { "Last.Systems.Save", "PictureBookSaveData", "get_ScenarioFlags", 0, 0 },
};
/* *failed: the game gave no answer. */
static uint64_t try_ask(int way, uint64_t obj, void **args, int *failed)
{
    *failed = 1;
    if (way >= MAP && !obj) return 0;
    if (!g_way[way].m) {
        uint64_t k = class_of(C, "Assembly-CSharp", g_way[way].ns, g_way[way].klass);
        if (!(g_way[way].m = method_of(C, k, g_way[way].name, g_way[way].n))) {
            if (!g_off++) w64_log("[guide] off: this game has no %s.%s", g_way[way].klass, g_way[way].name);
            return 0;
        }
    }
    return invoke(C, g_way[way].m, obj, args, failed);
}
static uint64_t ask(int way, uint64_t obj, void **args) { int failed; return try_ask(way, obj, args, &failed); }
static int ask_num(int way, uint64_t obj) { uint64_t box = ask(way, obj, NULL); return box ? (int)rd32(box + 16) : 0; }
/* Where a field is depends on the class that has it. `bits` is of two, the story's and the chests': one entry for each. */
enum { SCENARIO, TREASURE, STORY_BITS, CHEST_BITS, ITEMS, SIZE, SLOTS, LAST, ENTRIES, COUNT, GLOBAL, FIELDS };
static struct { const char *name; uint32_t at; } g_field[FIELDS] = {
    [SCENARIO] = { "scenario", 0 }, [TREASURE] = { "treasure", 0 }, [STORY_BITS] = { "bits", 0 }, [CHEST_BITS] = { "bits", 0 },
    [ITEMS] = { "_items", 0 }, [SIZE] = { "_size", 0 }, [SLOTS] = { "_slots", 0 }, [LAST] = { "_lastIndex", 0 }, [ENTRIES] = { "entries", 0 }, [COUNT] = { "count", 0 }, [GLOBAL] = { "global", 0 },
};
static uint64_t fld(uint64_t obj, int f)
{
    API(class_get_field_from_name); API(field_get_offset);
    if (!obj) return 0;
    if (!g_field[f].at) {
        uint64_t k = class_of_object(C, obj), p = w64_call(C, f_class_get_field_from_name, 2, k, PTR(g_field[f].name));
        if (p) g_field[f].at = (uint32_t)w64_call(C, f_field_get_offset, 1, p);
        if (!g_field[f].at) { if (!g_off++) w64_log("[guide] off: no field %s in %s", g_field[f].name, class_name(C, k)); return 0; }
    }
    return rd64(obj + g_field[f].at);
}
static int length(uint64_t array) { return array ? (int)rd32(array + 24) : 0; }
static int least(int a, int b) { return a < b ? a : b; }
/* The array of bits of the story (SCENARIO) or of the chests (TREASURE). */
static uint64_t bits_of(uint64_t store, int which) { return fld(fld(store, which), which == SCENARIO ? STORY_BITS : CHEST_BITS); }

/* Whether the opening scene is over: in all six games it ends with the first flag of the story, and then the party can walk. */
static int begun(uint64_t store)
{
    uint64_t bits = bits_of(store, SCENARIO);
    return length(bits) > 0 && (rd32(bits + 32) & 1);
}

/* ---- the answer, in parts: each is written again only when it is read again ---- */
static text_t g_now, g_slow, g_names, g_asking, *O;                 /* g_asking: the names that are still being asked for; all there = g_names */
static void __attribute__((format(printf, 1, 2))) put(const char *f, ...)
{
    if (O->full) return;
    va_list a; va_start(a, f);
    int k = vsnprintf(O->b + O->n, JSON_MAX - O->n, f, a);
    va_end(a);
    if (k < 0) return;
    if (O->n + (size_t)k < JSON_MAX) O->n += (size_t)k;
    else { O->n = JSON_MAX - 1; O->full = 1; }
}
static void flags(const char *key, uint64_t store, int which)
{
    uint64_t bits = bits_of(store, which);
    put(",\"%s\":\"", key);
    for (int i = 0, n = length(bits); i < WORDS; i++) put("%08x", i < n ? rd32(bits + 32 + 4 * (uint64_t)i) : 0);
    put("\"");
}
/* The numbers in a List<int>, a HashSet<int> { hash, next, value } or a Dictionary<int, int> { hash, next, key, value }: 4, 12 or 16 bytes each. */
static void numbers(const char *key, uint64_t array, int n, int each)
{
    int k = 0;
    put(",\"%s\":[", key);
    n = least(n, length(array));
    for (int i = 0; i < n && i < WORDS * 32; i++) {
        uint64_t at = array + 32 + (uint64_t)(i * each);
        if (each == 4 || (int)rd32(at) >= 0) {
            if (O->full || O->n > JSON_MAX / 2 - 1024) break;
            put("%s%d", k++ ? "," : "", (int)rd32(each == 4 ? at : at + 8));      /* (one that was taken out has no hash) */
        }
    }
    put("]");
}
/* What the warnings are about, beside the flags: words, abilities, from the record that all saves share the enemies beaten ("m") and the flags of the
 * story that were ever on ("v"), and the things in `want` ("i"): as they are when they are in the bag or worn, else with a minus; those of which the game does not say it are left out. */
static void remembered(uint64_t user, const char *want)
{
    uint64_t l = ask(KEYWORDS, user, NULL), saved = ask(SAVED, ask(RECORD, 0, NULL), NULL);
    numbers("w", fld(l, ITEMS), (int)fld(l, SIZE), 4);
    l = ask(LEARNED, user, NULL);
    numbers("a", fld(l, SLOTS), (int)fld(l, LAST), 12);
    l = ask(BEATEN, saved, NULL);
    numbers("m", fld(l, ENTRIES), (int)fld(l, COUNT), 16);
    l = ask(EVER, saved, NULL);
    uint64_t ever = fld(l, ITEMS);
    int n = least((int)fld(l, SIZE), length(ever));
    put(",\"v\":\"");
    for (int i = 0; i < WORDS; i++) {
        uint32_t w = 0;
        for (int b = 0; b < 32 && i * 32 + b < n; b++) if (rd32(ever + 32 + 4 * (uint64_t)(i * 32 + b))) w |= 1u << b;
        put("%08x", w);
    }
    put("\",\"i\":[");
    n = 0;
    for (const char *p = strchr(want, 'i'); p; p = strchr(p + 1, 'i')) {
        if ((p != want && p[-1] != ' ') || p[1] < '0' || p[1] > '9') continue;
        if (O->full || O->n > JSON_MAX / 2 - 1024) break;
        int id = atoi(p + 1), failed; void *a[1] = { &id };
        uint64_t has = try_ask(BAG, user, a, &failed);
        if (!failed) put("%s%d", n++ ? "," : "", has ? id : -id);
    }
    put("]");
}
/* A text of the game by its key, without the marks of its icons (<IC_SWORD>...). Nothing = the game has none. */
static void name(const char *id, char *key)
{
    API(string_new);
    uint8_t yes = 1;
    void *a[2] = { (void *)(uintptr_t)w64_call(C, f_string_new, 1, PTR(key)), &yes };
    uint64_t s = ask(MESSAGE, ask(TEXTS, 0, NULL), a);
    char *u = s ? w16_to_utf8((const uint16_t *)(uintptr_t)(s + 20), least((int)rd32(s + 16), 200)) : NULL;
    int mark = 0;
    put("%s\"%s\":\"", O->n ? "," : "", id);
    for (const char *c = u && strcmp(u, key) ? u : NULL; c && *c; c++)
        if (mark || *c == '<') mark = *c != '>';
        else if (*c == '"' || *c == '\\') put("\\%c", *c); else put("%c", (unsigned char)*c < 32 ? ' ' : *c);
    put("\"");
    free(u);
}
/* The names that are asked for, a few at a time: the game takes its time with each. 1 = some are still to come. */
static int g_known[KNOWN]; static int g_nknown;
static int names(const char *want)
{
    int fresh = 0, used;
    O = &g_asking;
    for (const char *p = want; *p; p += used) {
        char id[12], key[48]; int i = 0;
        used = 0;
        if (sscanf(p, " %11[c0-9]:%47[A-Z0-9_]%n", id, key, &used) != 2 || !used) break;
        int chest = *id == 'c', number = atoi(id + chest) * 2 + chest;
        if (!chest && *key != 'M') snprintf(key, sizeof key, "MSG_MAP_NAME_%02d", atoi(key));
        while (i < g_nknown && g_known[i] != number) i++;
        if (i < g_nknown) continue;
        if (g_nknown == KNOWN || g_asking.n > JSON_MAX / 2 - 1024) break;
        if (fresh++ == 4) return 1;
        name(id, key);
        g_known[g_nknown++] = number;
    }
    return 0;
}

#ifdef W64_TOUR
/* W64_DECK=<folder> (deck.c): the answer goes to guide.json there; what to name comes from the file "areas". */
static void to_file(void)
{
    static unsigned seq; static char b[JSON_MAX]; char path[300], l[ASK_MAX] = "";
    const char *dir = getenv("W64_DECK");
    FILE *f;
    if (!dir) return;
    w64_guide_want(1);
    snprintf(path, sizeof path, "%s/areas", dir);
    if ((f = fopen(path, "r"))) { if (!fgets(l, sizeof l, f)) l[0] = 0; fclose(f); }
    w64_guide_areas(l);
    size_t n = w64_guide_json(&seq, b, sizeof b);
    snprintf(path, sizeof path, "%s/guide.json", dir);
    if (n && (f = fopen(path, "w"))) { fwrite(b, 1, n, f); fclose(f); }
}
#endif

/* Called each time the main thread looks for messages: once per frame. */
void w64_guide_poll(CPU *c)
{
    static uint64_t main_thread; static int inside, warm, frame, loaded, walks, last = -1, more, turn, loads; static char want[ASK_MAX];
    static double sum, worst; static int turns; static uint64_t global;
    if (!main_thread) main_thread = w64_thread_id();
    if (w64_thread_id() != main_thread || inside || g_off) return;
#ifdef W64_TOUR
    if (frame % 30 == 0) to_file();
#endif
    if (!g_want || !g_asked) return;
    if (warm < 300) { warm += api("il2cpp_domain_get") != 0; return; }          /* the engine has started by then */
    if (frame++ % 6) return;
    inside = 1;
    C = c;
    uint64_t t0 = w64_now_ns();
    API(gc_disable); API(gc_enable);
    w64_call(c, f_gc_disable, 0);                             /* the objects that the answers bring are only held from here */
    int state = game_state(c);
    if (state == GS_MAP) goto done;                           /* between two maps: what was said still holds */
    int in = state >= GS_READY && state != GS_TITLE;
    uint64_t store = in ? ask(STORE, 0, NULL) : 0, user = in ? ask(USER, 0, NULL) : 0;
    walks = store && user && begun(store) && (walks || state == GS_PLAYER || state == GS_RIDE);      /* nothing is said before that */
    if (walks && !g_off) {
        int other = 0;                                        /* another thing in the bag is asked for: its answer does not wait */
        uint64_t save = fld(store, GLOBAL);                   /* only a load brings a new one (DataStorage.Deserialize), also of the same save */
        if (save != global) { global = save; loads++; }
        if (!loaded) { g_names.n = 0; g_names.full = 0; }
        if (!loaded || (last == GS_MENU && state != last)) { g_asking.n = 0; g_asking.full = 0; g_nknown = 0; more = 1; }      /* (the language may be another one: until all are there the old ones hold) */
        pthread_mutex_lock(&g_mu);
        if (strcmp(want, g_ask)) {
            snprintf(want, sizeof want, "%s", g_ask);
            more = 1;
            for (const char *p = strchr(want, 'i'); p && !other; p = strchr(p + 1, 'i'))
                other = (p == want || p[-1] == ' ') && p[1] >= '0' && p[1] <= '9';
        }
        pthread_mutex_unlock(&g_mu);
        if (more && state != GS_BATTLE && !(more = names(want))) g_names = g_asking;
        if (!loaded || (state != GS_BATTLE && (other || state != last || ++turn % 20 == 0))) {      /* (it changes slowly) */
            O = &g_slow; O->n = 0; O->full = 0;
            remembered(user, want);
        }
        O = &g_now; O->n = 0; O->full = 0;
        put("{\"game\":%d,\"loaded\":true,\"load\":%d,\"map\":%d,\"area\":%d", w64_deck_game(), loads, ask_num(MAP, user), ask_num(AREA, user));
        flags("s", store, SCENARIO);
        flags("t", store, TREASURE);
        put("%.*s,\"areas\":{%.*s}}", (int)g_slow.n, g_slow.b, (int)g_names.n, g_names.b);
        loaded = 1;
    } else in = 0;
    if (!in || g_off) {
        loaded = 0;
        O = &g_now; O->n = 0; O->full = 0;
        put("{\"game\":%d,\"loaded\":false}", w64_deck_game());
    }
    publish(&g_now);
    last = state;
done:
    w64_call(c, f_gc_enable, 0);
    double ms = (double)(w64_now_ns() - t0) / 1e6;
    sum += ms; if (ms > worst) worst = ms;
    if (++turns % 300 == 0) { w64_log("[guide] %.2f ms on average, %.1f at worst", sum / 300, worst); sum = worst = 0; }
    inside = 0;
}
