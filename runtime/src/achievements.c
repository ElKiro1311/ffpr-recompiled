/*
 * achievements.c - what a Steam client would remember: the progress and the achievements of each game.
 *
 * The games count for themselves. They ask Steam for the last numbers when they start (GetStat), send the new ones (SetStat)
 * and say what has been earned (SetAchievement). The goals are only in the game: AchievementManager.values has one entry for
 * each, with its name, its goal and how far it is, and one is earned when it gets to its goal. One name can have several
 * goals (monster_hunt: 100, 300 and 500). all_achievement has no goal: the game says when.
 *
 * <user dir>/achievements.txt, one per line (the app reads it too, Achievements.java):
 *   stat <name> <value>                       what the game sent
 *   earned <name>                             what the game said was earned
 *   goal <name> <type> <goal> <now> <when>    an entry of the game; when = seconds since 1970, 0 = not earned
 */
#define _GNU_SOURCE
#include "managed.h"
#include <errno.h>
#include <pthread.h>
#include <time.h>
#include <unistd.h>

#define MAX 128
#define NAME 48
typedef struct { char name[NAME]; int value; } stat_t;
typedef struct { char name[NAME]; int type, goal, now; long long when; } goal_t;

void (*w64_achievement_earned)(const char *name, int goal, int count);

static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;     /* the tables and the file */
static stat_t g_stat[MAX]; static int g_nstat;
static char g_earned[MAX][NAME]; static int g_nearned;
static goal_t g_goal[MAX]; static int g_ngoal;
static int g_loaded, g_unread;              /* g_unread: there is a file and it could not be read. It stays as it is */
static int g_changed;                        /* (atomic) the game has asked or said something: look at the goals */

static void path_of(char *out, size_t cap, const char *end) { snprintf(out, cap, "%s/achievements.txt%s", w64_userdir, end); }

static void load(void)                       /* (with g_mu) */
{
    char p[1200], l[256];
    if (g_loaded) return;
    g_loaded = 1;
    path_of(p, sizeof p, "");
    FILE *f = fopen(p, "r");
    if (!f) { g_unread = errno != ENOENT; if (g_unread) w64_log("[achievements] cannot read %s: nothing will be kept", p); return; }
    while (fgets(l, sizeof l, f)) {
        stat_t s; goal_t g; char e[NAME];
        if (g_nstat < MAX && sscanf(l, "stat %47s %d", s.name, &s.value) == 2) g_stat[g_nstat++] = s;
        else if (g_nearned < MAX && sscanf(l, "earned %47s", e) == 1) memcpy(g_earned[g_nearned++], e, NAME);
        else if (g_ngoal < MAX && sscanf(l, "goal %47s %d %d %d %lld", g.name, &g.type, &g.goal, &g.now, &g.when) == 5) g_goal[g_ngoal++] = g;
    }
    if (ferror(f)) { g_unread = 1; w64_log("[achievements] cannot read all of %s: nothing will be kept", p); }
    fclose(f);
    w64_log("[achievements] %d goals, %d numbers", g_ngoal, g_nstat);
}

static void save(void)                       /* (with g_mu) */
{
    char p[1200], tmp[1200];
    if (g_unread) return;
    path_of(p, sizeof p, "");
    path_of(tmp, sizeof tmp, ".new");
    FILE *f = fopen(tmp, "w");
    if (!f) { w64_log("[achievements] cannot write %s", tmp); return; }
    for (int i = 0; i < g_nstat; i++) fprintf(f, "stat %s %d\n", g_stat[i].name, g_stat[i].value);
    for (int i = 0; i < g_nearned; i++) fprintf(f, "earned %s\n", g_earned[i]);
    for (int i = 0; i < g_ngoal; i++) {
        const goal_t *g = &g_goal[i];
        fprintf(f, "goal %s %d %d %d %lld\n", g->name, g->type, g->goal, g->now, g->when);
    }
    int bad = fflush(f) || ferror(f) || fsync(fileno(f));
    if (fclose(f) || bad || rename(tmp, p)) { w64_log("[achievements] cannot write %s", p); unlink(tmp); }
}

static int good(const char *s) { size_t n = s ? strlen(s) : 0; return n && n < NAME && !strpbrk(s, " \t\r\n"); }
static int has_earned(const char *s) { for (int i = 0; i < g_nearned; i++) if (!strcmp(g_earned[i], s)) return 1; return 0; }
static void changed(void) { __atomic_store_n(&g_changed, 1, __ATOMIC_RELEASE); }

/* ---- what steam.c asks and says ---- */
int w64_stat_get(const char *name, int *value)               /* 0 = it was never set */
{
    int found = 0;
    pthread_mutex_lock(&g_mu);
    load();
    for (int i = 0; name && i < g_nstat; i++) if (!strcmp(g_stat[i].name, name)) { *value = g_stat[i].value; found = 1; break; }
    pthread_mutex_unlock(&g_mu);
    changed();
    return found;
}
void w64_stat_set(const char *name, int value)
{
    if (!good(name)) return;
    int i = 0;
    pthread_mutex_lock(&g_mu);
    load();
    while (i < g_nstat && strcmp(g_stat[i].name, name)) i++;
    if (i == g_nstat && i < MAX) { strcpy(g_stat[i].name, name); g_stat[i].value = !value; g_nstat++; }
    if (i < g_nstat && g_stat[i].value != value) { g_stat[i].value = value; changed(); }
    pthread_mutex_unlock(&g_mu);
}
int w64_achievement_get(const char *name)
{
    pthread_mutex_lock(&g_mu);
    load();
    int r = name && has_earned(name);
    pthread_mutex_unlock(&g_mu);
    return r;
}
void w64_achievement_set(const char *name)
{
    if (!good(name)) return;
    pthread_mutex_lock(&g_mu);
    load();
    if (!has_earned(name) && g_nearned < MAX) { strcpy(g_earned[g_nearned++], name); changed(); }
    pthread_mutex_unlock(&g_mu);
}

/* ---- the goals of the game (its main thread) ---- */
static uint32_t offset(CPU *c, uint64_t klass, const char *name)
{
    API(class_get_field_from_name); API(field_get_offset);
    uint64_t f = klass ? w64_call(c, f_class_get_field_from_name, 2, klass, PTR(name)) : 0;
    if (!f) w64_log("[achievements] no field %s", name);
    return f ? (uint32_t)w64_call(c, f_field_get_offset, 1, f) : 0;
}
static int ascii(uint64_t s, char *to)       /* a text of the game that is a name: 0 = it is not */
{
    int n = s ? (int)rd32(s + 16) : 0;
    if (n <= 0 || n >= NAME) return 0;
    for (int i = 0; i < n; i++) {
        uint32_t u = rd16(s + 20 + 2 * (uint64_t)i);
        if (u <= ' ' || u > '~') return 0;
        to[i] = (char)u;
    }
    to[n] = 0;
    return 1;
}
/* Reads the goals into to[]: how many, 0 = the game does not have them yet, -1 = this game has no such thing. */
static int read_goals(CPU *c, goal_t *to)
{
    static uint64_t manager, elem; static uint32_t o_name, o_type, o_now, o_goal;
    if (!manager) manager = method_of(c, class_of(c, "Assembly-CSharp", "Last.Management", "AchievementManager"), "get_Instance", 0);
    if (!manager) return -1;
    uint64_t v = field(c, invoke(c, manager, 0, NULL, NULL), "values"), items = field(c, v, "_items");
    int n = items ? (int)(uint32_t)field(c, v, "_size") : 0, k = 0;
    for (int i = 0; i < n && k < MAX; i++) {
        uint64_t o = rd64(items + 32 + 8 * (uint64_t)i);
        if (!o) continue;
        if (!elem) {
            elem = class_of_object(c, o);
            o_name = offset(c, elem, "achievmentId"); o_type = offset(c, elem, "type");      /* (spelled like this in the game) */
            o_now = offset(c, elem, "progressCurrentValue"); o_goal = offset(c, elem, "progressMaxValue");
        }
        if (!o_name || !o_type || !o_now || !o_goal) return -1;
        goal_t g = { .type = (int)rd32(o + o_type), .goal = (int)rd32(o + o_goal), .now = (int)rd32(o + o_now) };
        if (ascii(rd64(o + o_name), g.name)) to[k++] = g;
    }
    return k;
}

/* Called each time the main thread looks for messages, once per frame. The goals are only read some frames after the game
 * has said something, all at once: the end of a scene sends all its numbers together. */
void w64_achievements_poll(CPU *c)
{
    static uint64_t main_thread; static int inside, frame, off;
    static goal_t now[MAX];
    if (!main_thread) main_thread = w64_thread_id();
    if (inside || !__atomic_load_n(&g_changed, __ATOMIC_ACQUIRE) || w64_thread_id() != main_thread || ++frame % 30) return;
    __atomic_store_n(&g_changed, 0, __ATOMIC_RELEASE);
    inside = 1;
    int n = off ? 0 : read_goals(c, now), fresh = 0, first = 0;
    inside = 0;
    if (n < 0) { off = 1; w64_log("[achievements] this game does not say its goals"); }
    pthread_mutex_lock(&g_mu);
    for (int i = 0; i < n; i++) {
        int k = 0;
        while (k < g_ngoal && (strcmp(g_goal[k].name, now[i].name) || g_goal[k].goal != now[i].goal)) k++;
        if (k == MAX) break;
        if (k == g_ngoal) g_goal[g_ngoal++] = now[i];
        goal_t *g = &g_goal[k];
        g->type = now[i].type;
        g->now = now[i].now;
        if (!g->when && (g->goal > 0 ? g->now >= g->goal : has_earned(g->name))) {
            g->when = (long long)time(NULL);
            w64_log("[achievements] earned %s %d", g->name, g->goal);
            if (!fresh++) first = k;
        }
    }
    save();
    goal_t g = g_goal[first];
    pthread_mutex_unlock(&g_mu);
    if (fresh && w64_achievement_earned) w64_achievement_earned(g.name, g.goal, fresh);
}
