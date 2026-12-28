/*
 * test_walk.c - test_walk.sh: an invented module and table for walk.c (runtime/src/walk.c).
 *
 * Run with no arguments; exit 0 only if every case comes out right. Each case sets W64_WALK itself, except
 * the ones that call w64_walk_apply_table directly.
 */
#include "walk.h"
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define IMG_SIZE 0x1000u
#define TS 0x5F123456u

/* the log lines of the case that is running */
static char g_log[32][256];
static int g_nlog;

void w64_log(const char *fmt, ...)
{
    char buf[256];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    if (g_nlog < (int)(sizeof g_log / sizeof g_log[0])) snprintf(g_log[g_nlog++], sizeof g_log[0], "%s", buf);
    printf("    log: %s\n", buf);
}

static int g_fail, g_checks;

static void check(int ok, const char *what)
{
    g_checks++;
    if (!ok) {
        g_fail++;
        printf("FAIL  %s\n", what);
    } else {
        printf("ok    %s\n", what);
    }
}

static void log_reset(void) { g_nlog = 0; }

static int log_has(const char *a)
{
    for (int i = 0; i < g_nlog; i++) if (strstr(g_log[i], a)) return 1;
    return 0;
}

/*
 * Three sites in a 4 KiB image; the rest stays 0xCC.
 *  - SITE0 changes for 60, 80 and 120 (like the move magnification bytes, now that 80 also ends a little early).
 *  - SITE1 changes for 60, 80 and 120 (like the half-cell timer cut).
 *  - SITE2 changes for 80 only (like the two rounding calls).
 */
static const uint8_t k_now0[4] = { 0x11, 0x22, 0x33, 0x44 };
static const uint8_t k_60_0[4] = { 0xA1, 0xA2, 0xA3, 0xA4 };
static const uint8_t k_80_0[4] = { 0x81, 0x82, 0x83, 0x84 };
static const uint8_t k_120_0[4] = { 0xB1, 0xB2, 0xB3, 0xB4 };
static const uint8_t k_now1[8] = { 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08 };
static const uint8_t k_60_1[8] = { 0xC1, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8 };
static const uint8_t k_80_1[8] = { 0xE1, 0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8 };
static const uint8_t k_120_1[8] = { 0xD1, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8 };
static const uint8_t k_now2[5] = { 0xF1, 0xF2, 0xF3, 0xF4, 0xF5 };
static const uint8_t k_80_2[5] = { 0x90, 0x91, 0x92, 0x93, 0x94 };

#define SITE0 0x100u
#define SITE1 0x800u
#define SITE2 0x900u

static const w64_walk_site_t k_sites[3] = {
    { SITE0, 4, { 0x11, 0x22, 0x33, 0x44 }, { 0xA1, 0xA2, 0xA3, 0xA4 },
                { 0x81, 0x82, 0x83, 0x84 }, { 0xB1, 0xB2, 0xB3, 0xB4 } },
    { SITE1, 8, { 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08 },
                { 0xC1, 0xC2, 0xC3, 0xC4, 0xC5, 0xC6, 0xC7, 0xC8 },
                { 0xE1, 0xE2, 0xE3, 0xE4, 0xE5, 0xE6, 0xE7, 0xE8 },
                { 0xD1, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8 } },
    { SITE2, 5, { 0xF1, 0xF2, 0xF3, 0xF4, 0xF5 },
                { 0xF1, 0xF2, 0xF3, 0xF4, 0xF5 },
                { 0x90, 0x91, 0x92, 0x93, 0x94 },
                { 0xF1, 0xF2, 0xF3, 0xF4, 0xF5 } },
};

static const w64_walk_module_t k_mod = { "Fake.dll", TS, IMG_SIZE, k_sites, 3 };
static const w64_walk_table_t k_tab = { &k_mod, 1 };

static uint8_t g_orig[IMG_SIZE];
static uint8_t g_img[IMG_SIZE];
static uint8_t g_expected[IMG_SIZE];

static void image_reset(uint8_t *img)
{
    memset(img, 0xCC, IMG_SIZE);
    memcpy(img + SITE0, k_now0, sizeof k_now0);
    memcpy(img + SITE1, k_now1, sizeof k_now1);
    memcpy(img + SITE2, k_now2, sizeof k_now2);
}

/* what modules.c does: reads W64_WALK once, and only calls the walk when it is on */
static int run_env(uint8_t *img)
{
    log_reset();
    int o = w64_walk_option();
    if (o) return w64_walk_apply_table(&k_tab, img, IMG_SIZE, TS, IMG_SIZE, o);
    return 0;
}

static int same(const uint8_t *a, const uint8_t *b) { return memcmp(a, b, IMG_SIZE) == 0; }

/* W64_WALK in this process; "" is the same as unset to w64_walk_option */
static void env_put(const char *v)
{
#ifdef _WIN32
    static char buf[128];
    snprintf(buf, sizeof buf, "W64_WALK=%s", v);
    _putenv(buf);
#else
    setenv("W64_WALK", v, 1);
#endif
}

int main(void)
{
    image_reset(g_orig);

    /* 1. no variable: not a byte changes */
    env_put("");
    memcpy(g_img, g_orig, IMG_SIZE);
    int r = run_env(g_img);
    check(r == 0 && same(g_img, g_orig) && g_nlog == 0, "unset W64_WALK: no byte changes and nothing is logged");

    env_put("");
    memcpy(g_img, g_orig, IMG_SIZE);
    r = run_env(g_img);
    check(r == 0 && same(g_img, g_orig) && g_nlog == 0, "empty W64_WALK: no byte changes");

    /* 2. 60: exactly the sites that change for 60 */
    env_put("60");
    memcpy(g_img, g_orig, IMG_SIZE);
    r = run_env(g_img);
    memcpy(g_expected, g_orig, IMG_SIZE);
    memcpy(g_expected + SITE0, k_60_0, sizeof k_60_0);
    memcpy(g_expected + SITE1, k_60_1, sizeof k_60_1);
    check(r == 0 && same(g_img, g_expected), "W64_WALK=60: exactly the table's bytes for 60 change");
    check(g_nlog == 1 && log_has("option 60") && log_has("2 sites"), "W64_WALK=60: one line with the option and the site count");

    /* 3. 80: all three sites change now (SITE0 like the magnification bytes) */
    env_put("80");
    memcpy(g_img, g_orig, IMG_SIZE);
    r = run_env(g_img);
    memcpy(g_expected, g_orig, IMG_SIZE);
    memcpy(g_expected + SITE0, k_80_0, sizeof k_80_0);
    memcpy(g_expected + SITE1, k_80_1, sizeof k_80_1);
    memcpy(g_expected + SITE2, k_80_2, sizeof k_80_2);
    check(r == 0 && same(g_img, g_expected), "W64_WALK=80: exactly the table's bytes for 80 change (all three sites)");
    check(g_nlog == 1 && log_has("option 80") && log_has("3 sites"), "W64_WALK=80: one line with the option and the site count");

    /* 4. 120: exactly the sites that change for 120 */
    env_put("120");
    memcpy(g_img, g_orig, IMG_SIZE);
    r = run_env(g_img);
    memcpy(g_expected, g_orig, IMG_SIZE);
    memcpy(g_expected + SITE0, k_120_0, sizeof k_120_0);
    memcpy(g_expected + SITE1, k_120_1, sizeof k_120_1);
    check(r == 0 && same(g_img, g_expected), "W64_WALK=120: exactly the table's bytes for 120 change");
    check(g_nlog == 1 && log_has("option 120") && log_has("2 sites"), "W64_WALK=120: one line with the option and the site count");

    /* 5. one expected byte is different: all or nothing (site 0 was right, site 1 is not) */
    memcpy(g_img, g_orig, IMG_SIZE);
    g_img[SITE1 + 3] ^= 0xFF;
    memcpy(g_expected, g_img, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 60);
    check(r == -1 && same(g_img, g_expected), "a byte expected different: no site changes, not even the good one");
    check(g_nlog == 1 && log_has("0x800"), "a byte expected different: the log names the site");

    /* 6. another TimeDateStamp: no module of the table */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE, TS + 1, IMG_SIZE, 60);
    check(r == -1 && same(g_img, g_orig), "another TimeDateStamp: no byte changes");
    check(g_nlog == 1 && log_has("TimeDateStamp"), "another TimeDateStamp: the log says so");

    /* 6b. another SizeOfImage: no module of the table */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE + 0x1000, 60);
    check(r == -1 && same(g_img, g_orig), "another SizeOfImage: no byte changes");
    check(g_nlog == 1 && log_has("SizeOfImage"), "another SizeOfImage: the log says so");

    /* 7. a strange value: nothing changes and one line in the log */
    static const char *const weird[] = { "90", "0", "60x", " 60", "abc", "121", "80x", " 80", "081", "180", NULL };
    for (int i = 0; weird[i]; i++) {
        char what[128];
        env_put(weird[i]);
        memcpy(g_img, g_orig, IMG_SIZE);
        r = run_env(g_img);
        snprintf(what, sizeof what, "W64_WALK='%s': no byte changes and one line in the log", weird[i]);
        check(r == 0 && same(g_img, g_orig) && g_nlog == 1 && log_has(weird[i]), what);
    }

    /* 8. the game's own table has no module with these numbers: one line at most for the whole startup */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply(g_img, IMG_SIZE, TS, IMG_SIZE, 80);
    check(r == -1 && same(g_img, g_orig) && g_nlog == 0,
          "w64_walk_apply, module not in the table: no byte changes and no line yet");
    r = w64_walk_apply(g_img, IMG_SIZE, TS + 1, IMG_SIZE, 80);
    check(r == -1 && same(g_img, g_orig) && g_nlog == 0, "a second module not in the table: still no line");
    w64_walk_done();
    check(g_nlog == 1 && log_has("option 80") && log_has("in the table"),
          "w64_walk_done: one line says no module matched the table");
    log_reset();
    r = w64_walk_apply(g_img, IMG_SIZE, TS, IMG_SIZE, 0);
    w64_walk_done();
    check(r == 0 && same(g_img, g_orig) && g_nlog == 0, "w64_walk_apply with option 0: no byte changes and no line");

    /* 8b. w64_walk_apply with an option that is not 60, 80 or 120: one line, and done adds nothing */
    log_reset();
    r = w64_walk_apply(g_img, IMG_SIZE, TS, IMG_SIZE, 99);
    check(r == -1 && same(g_img, g_orig) && g_nlog == 1 && log_has("not 60, 80 or 120"),
          "w64_walk_apply with option 99: one line and no byte changes");
    w64_walk_done();
    check(g_nlog == 1, "w64_walk_done after a refusal: no second line");

    /* 9. option 0 and an option that is not 60, 80 or 120 in the table */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 0);
    check(r == 0 && same(g_img, g_orig) && g_nlog == 0, "option 0: no byte changes and no log");
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 99);
    check(r == -1 && same(g_img, g_orig) && g_nlog == 1, "option 99: no byte changes and one log line");

    /* 10. a site outside the image: nothing changes */
    static const w64_walk_site_t bad_sites[2] = {
        { SITE0, 4, { 0x11, 0x22, 0x33, 0x44 }, { 0xA1, 0xA2, 0xA3, 0xA4 },
                    { 0x81, 0x82, 0x83, 0x84 }, { 0xB1, 0xB2, 0xB3, 0xB4 } },
        { IMG_SIZE - 4, 8, { 0, 0, 0, 0, 0, 0, 0, 0 }, { 0 }, { 0 }, { 0 } },
    };
    static const w64_walk_module_t bad_mod = { "Fake.dll", TS, IMG_SIZE, bad_sites, 2 };
    static const w64_walk_table_t bad_tab = { &bad_mod, 1 };
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&bad_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 60);
    check(r == -1 && same(g_img, g_orig), "a site outside the image: no site changes");
    check(g_nlog == 1 && log_has("outside"), "a site outside the image: the log says so");

    /* 11. an image shorter than SizeOfImage: nothing changes */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_walk_apply_table(&k_tab, g_img, IMG_SIZE - 1, TS, IMG_SIZE, 60);
    check(r == -1 && same(g_img, g_orig) && g_nlog == 1, "image shorter than SizeOfImage: no byte changes");

    /* 12. a table with one site only touches that site */
    static const w64_walk_module_t one_mod = { "Fake.dll", TS, IMG_SIZE, k_sites, 1 };
    static const w64_walk_table_t one_tab = { &one_mod, 1 };
    memcpy(g_img, g_orig, IMG_SIZE);
    memcpy(g_expected, g_orig, IMG_SIZE);
    memcpy(g_expected + SITE0, k_60_0, sizeof k_60_0);
    log_reset();
    r = w64_walk_apply_table(&one_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 60);
    check(r == 0 && same(g_img, g_expected) && g_nlog == 1 && log_has("1 sites"), "one site in the table: only it changes");

    /* 13. two modules in the table: the one matching both numbers is used */
    static const w64_walk_module_t both[2] = {
        { "Other.dll", TS + 7, IMG_SIZE, k_sites, 3 },
        { "Fake.dll", TS, IMG_SIZE, k_sites, 3 },
    };
    static const w64_walk_table_t both_tab = { both, 2 };
    memcpy(g_img, g_orig, IMG_SIZE);
    memcpy(g_expected, g_orig, IMG_SIZE);
    memcpy(g_expected + SITE0, k_80_0, sizeof k_80_0);
    memcpy(g_expected + SITE1, k_80_1, sizeof k_80_1);
    memcpy(g_expected + SITE2, k_80_2, sizeof k_80_2);
    log_reset();
    r = w64_walk_apply_table(&both_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 80);
    check(r == 0 && same(g_img, g_expected) && g_nlog == 1 && log_has("Fake.dll"),
          "two modules in the table: the one with the same numbers is changed");

    printf("%d checks, %d failed\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}
