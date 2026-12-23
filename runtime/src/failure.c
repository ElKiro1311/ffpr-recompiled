/*
 * failure.c - why a game did not get to its first image, so that the list of games can say it (Failure.java).
 *
 * <user dir>/failure.txt, one "name=value" per line. A game writes it when it starts and removes it with its first image, so a
 * game that works leaves none. It also goes when the player or Android put the game away before that, unless something has
 * already failed. What is left when the game is over is what the player is told:
 *   kind=gpu       there is no Direct3D device; DXVK says what the graphics chip lacks (gfx/dxvk/hp_why.h)
 *   kind=closed    the game ended by itself
 *   kind=pending   the process died without a word (a crash)
 */
#define _GNU_SOURCE
#include "w64.h"
#include <pthread.h>
#include <unistd.h>

void (*w64_failure_show)(void);

enum { PENDING, CLOSED, DEVICE };

static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_on, g_kind, g_away, g_custom;
static int g_image, g_over;                  /* (atomic: there has been an image; the end has been dealt with) */
static char g_gpu[192], g_msgbox[1024], g_facts[4096];

static void path_of(char *out, size_t cap, const char *name) { snprintf(out, cap, "%s/%s", w64_userdir, name); }

static void one_line(char *s)
{
    for (; *s; s++) if (*s == '\r' || *s == '\n') *s = ' ';
}

static void save(void)                       /* (with g_mu) */
{
    char p[1200], tmp[1216];
    if (!g_on || __atomic_load_n(&g_image, __ATOMIC_ACQUIRE)) return;
    path_of(p, sizeof p, "failure.txt");
    if (g_kind == PENDING && g_away) { unlink(p); return; }
    snprintf(tmp, sizeof tmp, "%s.new", p);
    FILE *f = fopen(tmp, "w");
    if (!f) return;
    fprintf(f, "kind=%s\n", g_kind == DEVICE ? "gpu" : g_kind == CLOSED ? "closed" : "pending");
    if (g_custom) fputs("custom=1\n", f);
    fputs(g_facts, f);
    if (g_gpu[0] && strncmp(g_facts, "gpu=", 4) && !strstr(g_facts, "\ngpu=")) fprintf(f, "gpu=%s\n", g_gpu);
    if (g_msgbox[0]) fprintf(f, "msgbox=%s\n", g_msgbox);
    if (fclose(f) || rename(tmp, p)) unlink(tmp);
}

/* A game starts: what the last one left goes away. custom_driver: the player chose a Vulkan driver of their own. */
void w64_failure_start(int custom_driver)
{
    char p[1200];
    pthread_mutex_lock(&g_mu);
    g_on = 1;
    g_custom = custom_driver;
    path_of(p, sizeof p, "failure-seen.txt");
    unlink(p);
    save();
    pthread_mutex_unlock(&g_mu);
}

/* The name of the graphics chip, for when DXVK does not get as far as giving it. */
void w64_failure_gpu_name(const char *name)
{
    pthread_mutex_lock(&g_mu);
    snprintf(g_gpu, sizeof g_gpu, "%s", name);
    one_line(g_gpu);
    save();
    pthread_mutex_unlock(&g_mu);
}

/* DXVK cannot give the game a device: lines "name=value" that say why. */
void w64_failure_facts(const char *facts)
{
    for (const char *s = facts; *s; ) {
        int n = (int)strcspn(s, "\n");
        w64_log("[failure] %.*s", n, s);
        s += n + (s[n] != 0);
    }
    pthread_mutex_lock(&g_mu);
    g_kind = DEVICE;
    snprintf(g_facts, sizeof g_facts, "%s", facts);
    save();
    pthread_mutex_unlock(&g_mu);
}

/* A call that makes a Direct3D device (or the DXGI factory before it) has ended. A game may ask again after a refusal. */
void w64_failure_device(int failed)
{
    pthread_mutex_lock(&g_mu);
    if (failed) g_kind = DEVICE;
    else if (g_kind == DEVICE) { g_kind = PENDING; g_facts[0] = 0; }
    save();
    pthread_mutex_unlock(&g_mu);
}

void w64_failure_msgbox(const char *title, const char *text)
{
    pthread_mutex_lock(&g_mu);
    snprintf(g_msgbox, sizeof g_msgbox, "%s%s%s", title, *title && *text ? ": " : "", text);
    one_line(g_msgbox);
    save();
    pthread_mutex_unlock(&g_mu);
}

/* The game has shown an image: it works, and there is nothing to explain. */
void w64_failure_presented(void)
{
    if (__atomic_load_n(&g_image, __ATOMIC_RELAXED) || __atomic_exchange_n(&g_image, 1, __ATOMIC_ACQ_REL)) return;
    w64_log("[failure] first image");
    pthread_mutex_lock(&g_mu);
    if (g_on) {
        char p[1200];
        path_of(p, sizeof p, "failure.txt");
        unlink(p);
    }
    pthread_mutex_unlock(&g_mu);
}

/* 1: the player or Android put the game away (background, back); 0: it is in front again. */
void w64_failure_away(int away)
{
    pthread_mutex_lock(&g_mu);
    g_away = away;
    save();
    pthread_mutex_unlock(&g_mu);
}

/* The game ends by itself. Not for the end that the player or Android ask for. */
void w64_failure_closed(void)
{
    if (__atomic_load_n(&g_image, __ATOMIC_ACQUIRE) || __atomic_exchange_n(&g_over, 1, __ATOMIC_ACQ_REL)) return;
    pthread_mutex_lock(&g_mu);
    if (g_kind == PENDING) g_kind = CLOSED;
    save();
    pthread_mutex_unlock(&g_mu);
    if (g_on && w64_failure_show) w64_failure_show();
}
