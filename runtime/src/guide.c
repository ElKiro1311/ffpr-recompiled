/* The guide of the second screen: how far the player has got, for Guide.java, which knows what is left to find.
 * A few times a second, from the game's own main thread: the flags of the story and of the chests (two arrays of bits) and the map.
 * The answer is left as one JSON, only when something has changed. Nothing is done unless the player has turned the guide on. */
#define _GNU_SOURCE
#include "managed.h"
#include <pthread.h>
#include <stdarg.h>

#define JSON_MAX (32 << 10)
#define WORDS 32                                             /* of 32 flags each: all that the games use */
typedef struct { char b[JSON_MAX]; size_t n; unsigned seq; } text_t;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static text_t g_out;
#define ASK_MAX 4096
#define KNOWN 256                                            /* names at a time; there are fewer places than that */
/* What to name: "16:79" a place, area:number of its text. */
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
enum { STORE, USER, TEXTS, MAP, AREA, MESSAGE, WAYS };
static struct { const char *ns, *klass, *name; int n; uint64_t m; } g_way[WAYS] = {
    [STORE] = { "Last.Interpreter", "DataStorage", "get_Instance", 0, 0 }, [USER] = { "Last.Management", "UserDataManager", "Instance", 0, 0 },
    [TEXTS] = { "Last.Management", "MessageManager", "get_Instance", 0, 0 },
    [MAP] = { "Last.Management", "UserDataManager", "get_CurrentMapId", 0, 0 }, [AREA] = { "Last.Management", "UserDataManager", "get_CurrentAreaId", 0, 0 },
    [MESSAGE] = { "Last.Management", "MessageManager", "GetMessage", 2, 0 },
};
static uint64_t ask(int way, uint64_t obj, void **args)
{
    if (way >= MAP && !obj) return 0;
    if (!g_way[way].m) {
        uint64_t k = class_of(C, "Assembly-CSharp", g_way[way].ns, g_way[way].klass);
        if (!(g_way[way].m = method_of(C, k, g_way[way].name, g_way[way].n))) {
            if (!g_off++) w64_log("[guide] off: this game has no %s.%s", g_way[way].klass, g_way[way].name);
            return 0;
        }
    }
    return invoke(C, g_way[way].m, obj, args, NULL);
}
static int ask_num(int way, uint64_t obj) { uint64_t box = ask(way, obj, NULL); return box ? (int)rd32(box + 16) : 0; }
/* Where a field is depends on the class that has it. `bits` is of two, the story's and the chests': one entry for each. */
enum { SCENARIO, TREASURE, STORY_BITS, CHEST_BITS, FIELDS };
static struct { const char *name; uint32_t at; } g_field[FIELDS] = {
    [SCENARIO] = { "scenario", 0 }, [TREASURE] = { "treasure", 0 }, [STORY_BITS] = { "bits", 0 }, [CHEST_BITS] = { "bits", 0 },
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
static text_t g_now, g_names, g_asking, *O;                   /* g_asking: the names that are still being asked for; all there = g_names */
static void __attribute__((format(printf, 1, 2))) put(const char *f, ...)
{
    va_list a; va_start(a, f);
    int k = vsnprintf(O->b + O->n, JSON_MAX - O->n, f, a);
    va_end(a);
    if (k > 0) O->n = O->n + (size_t)k < JSON_MAX ? O->n + (size_t)k : JSON_MAX - 1;
}
static void flags(const char *key, uint64_t store, int which)
{
    uint64_t bits = bits_of(store, which);
    put(",\"%s\":\"", key);
    for (int i = 0, n = length(bits); i < WORDS; i++) put("%08x", i < n ? rd32(bits + 32 + 4 * (uint64_t)i) : 0);
    put("\"");
}
/* A text of the game by its key. Nothing = the game has none. */
static void name(int id, char *key)
{
    API(string_new);
    uint8_t yes = 1;
    void *a[2] = { (void *)(uintptr_t)w64_call(C, f_string_new, 1, PTR(key)), &yes };
    uint64_t s = ask(MESSAGE, ask(TEXTS, 0, NULL), a);
    char *u = s ? w16_to_utf8((const uint16_t *)(uintptr_t)(s + 20), least((int)rd32(s + 16), 200)) : NULL;
    put("%s\"%d\":\"", O->n ? "," : "", id);
    for (const char *c = u && strcmp(u, key) ? u : NULL; c && *c; c++)
        if (*c == '"' || *c == '\\') put("\\%c", *c); else put("%c", (unsigned char)*c < 32 ? ' ' : *c);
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
        char key[48]; int id, text, i = 0;
        used = 0;
        if (sscanf(p, " %d:%d%n", &id, &text, &used) != 2 || !used) break;
        snprintf(key, sizeof key, "MSG_MAP_NAME_%02d", text);
        while (i < g_nknown && g_known[i] != id) i++;
        if (i < g_nknown) continue;
        if (g_nknown == KNOWN || g_asking.n > JSON_MAX / 2) break;
        if (fresh++ == 4) return 1;
        name(id, key);
        g_known[g_nknown++] = id;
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
    static uint64_t main_thread; static int inside, warm, frame, loaded, walks, last = -1, more; static char want[ASK_MAX];
    static double sum, worst; static int turns;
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
        if (!loaded) g_names.n = 0;
        if (!loaded || (last == GS_MENU && state != last)) { g_asking.n = 0; g_nknown = 0; more = 1; }      /* (the language may be another one: until all are there the old ones hold) */
        pthread_mutex_lock(&g_mu);
        if (strcmp(want, g_ask)) { strcpy(want, g_ask); more = 1; }
        pthread_mutex_unlock(&g_mu);
        if (more && state != GS_BATTLE && !(more = names(want))) g_names = g_asking;
        O = &g_now; O->n = 0;
        put("{\"game\":%d,\"loaded\":true,\"map\":%d,\"area\":%d", w64_deck_game(), ask_num(MAP, user), ask_num(AREA, user));
        flags("s", store, SCENARIO);
        flags("t", store, TREASURE);
        put(",\"areas\":{%.*s}}", (int)g_names.n, g_names.b);
        loaded = 1;
    } else in = 0;
    if (!in || g_off) {
        loaded = 0;
        O = &g_now; O->n = 0;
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
