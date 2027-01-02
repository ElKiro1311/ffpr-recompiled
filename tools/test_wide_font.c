/*
 * test_wide_font.c - test_wide_font.sh: the wide (Japanese) font option
 * (runtime/src/widefont.c). No device and no game needed.
 *
 *  - Paths: with the option on, font_en/fr/it/de/es/pt.bundle (any case, any prefix)
 *    become font_ja.bundle; font_ja, font_ko and look-alike names do not. With the
 *    option off nothing changes.
 *  - Module: an invented table (the patch changes exactly its sites, with option off
 *    nothing changes, and one unexpected byte refuses the whole change).
 *  - The game's own table: a made-up image of each game's real SizeOfImage holds the
 *    expected bytes at every site; the patch must change them to the Japanese case
 *    (and Font08 to FOT-NewRodinPro-DB). FF1 and FF6 also check hand-written values
 *    read from their GameAssembly.dll, so removing the change fails here.
 *  - The bundle redirect in place (w64_host_path's hook) only happens once a module
 *    was patched: before that, and when the patch is refused, the Latin bundle stays.
 *
 * Run with no arguments; exit 0 only if every case comes out right.
 */
#include "../runtime/src/widefont.c"

#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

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

static void env_put(const char *v)
{
#ifdef _WIN32
    static char buf[128];
    snprintf(buf, sizeof buf, "W64_WIDE_FONT=%s", v);
    _putenv(buf);
#else
    setenv("W64_WIDE_FONT", v, 1);
#endif
}

static uint32_t get32(const uint8_t *img, uint32_t rva)
{
    uint32_t v;
    memcpy(&v, img + rva, 4);
    return v;
}

static void put32(uint8_t *img, uint32_t rva, uint32_t v) { memcpy(img + rva, &v, 4); }

/* ------------------------------------------------------------------ paths */

static void redirect_case(const char *path, int enabled, const char *want, int want_ret, const char *what)
{
    char out[1024];
    int r = w64_wide_font_redirect(path, out, sizeof out, enabled);
    char msg[2048];
    snprintf(msg, sizeof msg, "%s (got \"%s\", ret %d)", what, out, r);
    check(r == want_ret && !strcmp(out, want), msg);
}

static void test_paths(void)
{
    static const char *lat[] = { "en", "fr", "it", "de", "es", "pt" };
    for (size_t i = 0; i < sizeof lat / sizeof lat[0]; i++) {
        char path[256], want[256], what[256];
        snprintf(path, sizeof path, "/data/user/0/org.ffpr.android/files/games/FFI/FINAL FANTASY_Data/StreamingAssets/font_%s.bundle", lat[i]);
        snprintf(want, sizeof want, "/data/user/0/org.ffpr.android/files/games/FFI/FINAL FANTASY_Data/StreamingAssets/font_ja.bundle");
        snprintf(what, sizeof what, "on: font_%s.bundle is served as font_ja.bundle", lat[i]);
        redirect_case(path, 1, want, 1, what);
        snprintf(what, sizeof what, "off: font_%s.bundle stays", lat[i]);
        redirect_case(path, 0, path, 0, what);
    }
    redirect_case("C:\\Game\\FINAL FANTASY_Data\\StreamingAssets\\font_fr.bundle", 1,
                  "C:\\Game\\FINAL FANTASY_Data\\StreamingAssets\\font_ja.bundle", 1,
                  "on: a Windows path with backslashes is redirected keeping the prefix");
    redirect_case("font_es.bundle", 1, "font_ja.bundle", 1, "on: a bare font_es.bundle is redirected");
    redirect_case("/x/FONT_PT.BUNDLE", 1, "/x/font_ja.bundle", 1, "on: an upper-case name is redirected");
    redirect_case("/x/Font_De.Bundle", 1, "/x/font_ja.bundle", 1, "on: a mixed-case name is redirected");

    static const char *keep[] = {
        "/x/font_ja.bundle", "/x/font_ko.bundle", "/x/font_zh.bundle", "/x/font_ru.bundle",
        "/x/font_th.bundle", "/x/font_en2.bundle", "/x/font_eng.bundle", "/x/font_e.bundle",
        "/x/font_en.bundle.bak", "/x/myfont_en.bundle", "/x/font_en.txt", "/x/font_en.bundl",
        "/x/fonts/font_en.bundle/other.bin", "", "/x/", "/x/bundle",
    };
    for (size_t i = 0; i < sizeof keep / sizeof keep[0]; i++) {
        char what[256];
        snprintf(what, sizeof what, "on: \"%s\" is not redirected", keep[i]);
        redirect_case(keep[i], 1, keep[i], 0, what);
    }

    char tiny[8];
    int r = w64_wide_font_redirect("/long/path/font_en.bundle", tiny, sizeof tiny, 1);
    check(r == 0 && strlen(tiny) < sizeof tiny, "on: a too-small output buffer copies unchanged and reports 0");
}

/* ------------------------------------------------------------------ invented module */

#define IMG_SIZE 0x1000u
#define TS 0x5F123456u
#define S0 0x100u
#define S1 0x104u
#define S2 0x900u

static const w64_wide_font_site_t k_sites[3] = {
    { S0, { 0x11, 0x22, 0x33, 0x44 }, { 0xA1, 0xA2, 0xA3, 0xA4 } },
    { S1, { 0x55, 0x66, 0x77, 0x18 }, { 0xA1, 0xA2, 0xA3, 0xA4 } },
    { S2, { 0xF1, 0xF2, 0xF3, 0xF4 }, { 0x90, 0x91, 0x92, 0x93 } },
};
static const w64_wide_font_module_t k_mod = { "Fake.dll", TS, IMG_SIZE, k_sites, 3, NULL, 0 };
static const w64_wide_font_table_t k_tab = { &k_mod, 1 };

static uint8_t g_img[IMG_SIZE], g_orig[IMG_SIZE], g_want[IMG_SIZE];

static void image_reset(uint8_t *img)
{
    memset(img, 0xCC, IMG_SIZE);
    for (int i = 0; i < 3; i++) memcpy(img + k_sites[i].rva, k_sites[i].now, 4);
}

static void test_invented(void)
{
    image_reset(g_orig);

    /* off: nothing changes, nothing logged */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    int r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 0);
    check(r == 0 && !memcmp(g_img, g_orig, IMG_SIZE) && g_nlog == 0,
          "invented, option off: no byte changes and nothing is logged");

    /* on: exactly the three sites change */
    memcpy(g_img, g_orig, IMG_SIZE);
    memcpy(g_want, g_orig, IMG_SIZE);
    for (int i = 0; i < 3; i++) memcpy(g_want + k_sites[i].rva, k_sites[i].put, 4);
    log_reset();
    r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 1);
    check(r == 1 && !memcmp(g_img, g_want, IMG_SIZE), "invented, option on: exactly the table's bytes change");
    check(g_nlog == 1 && log_has("wide font on") && log_has("3 sites") && log_has("Fake.dll"),
          "invented, option on: one line with the site count and the module");

    /* one unexpected byte: all or nothing, the good sites do not change either */
    memcpy(g_img, g_orig, IMG_SIZE);
    g_img[S1 + 2] ^= 0xFF;
    memcpy(g_want, g_img, IMG_SIZE);
    log_reset();
    r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 1);
    check(r == -1 && !memcmp(g_img, g_want, IMG_SIZE),
          "invented, one byte unexpected: no site changes, not even the good ones");
    check(g_nlog == 1 && log_has("0x104"), "invented, one byte unexpected: the log names the site");

    /* another TimeDateStamp / SizeOfImage: no module in the table */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE, TS + 1, IMG_SIZE, 1);
    check(r == -1 && !memcmp(g_img, g_orig, IMG_SIZE) && log_has("TimeDateStamp"),
          "invented, another TimeDateStamp: no byte changes and the log says so");
    log_reset();
    r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE, TS, IMG_SIZE + 0x1000, 1);
    check(r == -1 && !memcmp(g_img, g_orig, IMG_SIZE), "invented, another SizeOfImage: no byte changes");

    /* a site outside the image */
    static const w64_wide_font_site_t bad_sites[2] = {
        { S0, { 0x11, 0x22, 0x33, 0x44 }, { 0xA1, 0xA2, 0xA3, 0xA4 } },
        { IMG_SIZE - 2, { 0, 0, 0, 0 }, { 0, 0, 0, 0 } },
    };
    static const w64_wide_font_module_t bad_mod = { "Fake.dll", TS, IMG_SIZE, bad_sites, 2, NULL, 0 };
    static const w64_wide_font_table_t bad_tab = { &bad_mod, 1 };
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_wide_font_apply_table(&bad_tab, g_img, IMG_SIZE, TS, IMG_SIZE, 1);
    check(r == -1 && !memcmp(g_img, g_orig, IMG_SIZE) && log_has("outside"),
          "invented, a site outside the image: no site changes");

    /* an image shorter than SizeOfImage */
    memcpy(g_img, g_orig, IMG_SIZE);
    log_reset();
    r = w64_wide_font_apply_table(&k_tab, g_img, IMG_SIZE - 1, TS, IMG_SIZE, 1);
    check(r == -1 && !memcmp(g_img, g_orig, IMG_SIZE), "invented, image shorter than SizeOfImage: no byte changes");
}

/* ------------------------------------------------------------------ apply/done logging */

static void test_apply_logging(void)
{
    uint8_t img[0x100];
    memset(img, 0xCC, sizeof img);

    log_reset();
    int r = w64_wide_font_apply(img, sizeof img, 0xDEADBEEFu, 0x1000u, 1);
    check(r == -1 && g_nlog == 0, "apply, a module not in the table: no byte changes and no line yet");
    r = w64_wide_font_apply(img, sizeof img, 0x12345678u, 0x2000u, 1);
    check(r == -1 && g_nlog == 0, "apply, a second module not in the table: still no line");
    w64_wide_font_done();
    check(g_nlog == 1 && log_has("no module") && log_has("nothing changed"),
          "done: one line says no module matched the table");

    log_reset();
    r = w64_wide_font_apply(img, sizeof img, 0xDEADBEEFu, 0x1000u, 0);
    w64_wide_font_done();
    check(r == 0 && g_nlog == 0, "apply with the option off: no byte changes and no line");
}

/* ------------------------------------------------------------------ the game's own table */

static uint8_t *real_image(const w64_wide_font_module_t *m, int corrupt_site, int corrupt_patch)
{
    size_t soi = m->size_of_image;
    uint8_t *img = calloc(1, soi);
    if (!img) return NULL;
    memset(img, 0xCC, soi);
    for (int i = 0; i < m->n_sites; i++) memcpy(img + m->sites[i].rva, m->sites[i].now, 4);
    for (int i = 0; i < m->n_patches; i++) memcpy(img + m->patches[i].rva, m->patches[i].now, m->patches[i].len);
    if (corrupt_site >= 0) img[m->sites[corrupt_site].rva + 1] ^= 0xFF;
    if (corrupt_patch >= 0) img[m->patches[corrupt_patch].rva + 1] ^= 0xFF;
    return img;
}

static void test_real_game(int game)
{
    const w64_wide_font_module_t *m = &g_wide_font_mods[game];
    char what[256];
    size_t soi = m->size_of_image;

    uint8_t *img = real_image(m, -1, -1);
    uint8_t *pristine = real_image(m, -1, -1);
    check(img && pristine, "real table: the made-up images are there");
    if (!img || !pristine) { free(img); free(pristine); return; }

    log_reset();
    int r = w64_wide_font_apply_table(&g_wide_font_table, img, soi, m->time_date_stamp, m->size_of_image, 1);
    int ok = (r == 1);
    for (int i = 0; i < m->n_sites; i++)
        if (memcmp(img + m->sites[i].rva, m->sites[i].put, 4) != 0) ok = 0;
    for (int i = 0; i < m->n_patches; i++)
        if (memcmp(img + m->patches[i].rva, m->patches[i].put, m->patches[i].len) != 0) ok = 0;
    /* nothing outside the sites and patches moves */
    for (int i = 0; i < m->n_sites; i++) memcpy(pristine + m->sites[i].rva, m->sites[i].put, 4);
    for (int i = 0; i < m->n_patches; i++) memcpy(pristine + m->patches[i].rva, m->patches[i].put, m->patches[i].len);
    if (memcmp(img, pristine, soi) != 0) ok = 0;
    snprintf(what, sizeof what, "FF%d table: on changes exactly its %d entries and %d code patches (its SizeOfImage %#x image)",
             game + 1, m->n_sites, m->n_patches, m->size_of_image);
    check(ok, what);
    free(img); free(pristine);

    /* one unexpected byte in this game's entries: nothing changes at all */
    img = real_image(m, 3, -1);
    pristine = real_image(m, 3, -1);
    log_reset();
    r = w64_wide_font_apply_table(&g_wide_font_table, img, soi, m->time_date_stamp, m->size_of_image, 1);
    snprintf(what, sizeof what, "FF%d table: one byte unexpected in sites refuses the whole change", game + 1);
    check(r == -1 && img && pristine && !memcmp(img, pristine, soi), what);
    free(img); free(pristine);

    /* one unexpected byte in a code patch: nothing changes at all (not even sites) */
    img = real_image(m, -1, 1);
    pristine = real_image(m, -1, 1);
    log_reset();
    r = w64_wide_font_apply_table(&g_wide_font_table, img, soi, m->time_date_stamp, m->size_of_image, 1);
    snprintf(what, sizeof what, "FF%d table: one byte unexpected in code patches refuses the whole change", game + 1);
    check(r == -1 && img && pristine && !memcmp(img, pristine, soi), what);
    free(img); free(pristine);
}

static void test_hand_values(void)
{
    /* Hand-written from FF1 GameAssembly.dll: language table at RVA 0x9B5F8C, the En
     * entry (index 1) at 0x9B5F90 holds the En case 0x9B5DEB and must become the Ja
     * case 0x9B5D55; the Japanese Font07 (0x9B5FD4, SE-ALPSTN__), Font08 (0x9B5FD8,
     * PIXELREMASTERFONT) and Font10 (0x9B5FE0, sqex-MonoSix) entries must all become
     * the FOT-NewRodinPro-DB block 0x9B5D6B. The Ja entry itself (0x9B5F8C) must not move. */
    const w64_wide_font_module_t *m1 = &g_wide_font_mods[0];
    uint8_t *img = real_image(m1, -1, -1);
    put32(img, 0x9B5F8C, 0x9B5D55);
    log_reset();
    int r = w64_wide_font_apply_table(&g_wide_font_table, img, m1->size_of_image,
                                      m1->time_date_stamp, m1->size_of_image, 1);
    check(r == 1 && get32(img, 0x9B5F90) == 0x9B5D55 && get32(img, 0x9B5FB8) == 0x9B5D55 &&
          get32(img, 0x9B5FD4) == 0x9B5D6B && get32(img, 0x9B5FD8) == 0x9B5D6B &&
          get32(img, 0x9B5FE0) == 0x9B5D6B && get32(img, 0x9B5F8C) == 0x9B5D55,
          "FF1 hand values: En/Pt take Ja, Font07/08/10 take FOT-NewRodinPro-DB, Ja stays");
    free(img);

    /* FF6: language table at 0xB54FE8, En entry at 0xB54FEC (0xB54E40 -> Ja 0xB54D98);
     * Font07 (0xB55030), Font08 (0xB55034) and Font10 (0xB5503C) -> Rodin block 0xB54DAD. */
    const w64_wide_font_module_t *m6 = &g_wide_font_mods[5];
    img = real_image(m6, -1, -1);
    put32(img, 0xB54FE8, 0xB54D98);
    log_reset();
    r = w64_wide_font_apply_table(&g_wide_font_table, img, m6->size_of_image,
                                  m6->time_date_stamp, m6->size_of_image, 1);
    check(r == 1 && get32(img, 0xB54FEC) == 0xB54D98 && get32(img, 0xB55014) == 0xB54D98 &&
          get32(img, 0xB55030) == 0xB54DAD && get32(img, 0xB55034) == 0xB54DAD &&
          get32(img, 0xB5503C) == 0xB54DAD && get32(img, 0xB54FE8) == 0xB54D98,
          "FF6 hand values: En/Pt take Ja, Font07/08/10 take FOT-NewRodinPro-DB, Ja stays");
    free(img);
}

/* ------------------------------------------------------------------ bundle font coverage */

/* Every font name that CreateFontParameter's Japanese table can return for Font01..Font10
 * in FF1..FF6 (read from each game's GameAssembly.dll). When the option is on, Latin
 * bundles are served from font_ja.bundle, which only contains FOT-NewRodinPro-DB,
 * FOT-NewCezannePro-B and PIXELREMASTERFONT (PIXELREMASTERFONT lacks Latin accents).
 * Arial.ttf is Unity's builtin resource, loaded via Resources.GetBuiltinResource.
 * SE-ALPSTN__.TTF and sqex-MonoSix.ttf are NOT in font_ja.bundle and leave
 * FontParameter.FontInstance null (NullReferenceException on boot). */
typedef struct {
    uint32_t ja_tbl;
    uint32_t blocks[10];
} ja_font_table_t;

static const ja_font_table_t k_ja_tables[6] = {
    { 0x9B5FBCu, { 0x9B5D6Bu, 0x9B5D8Bu, 0x9B5DABu, 0x9B5D8Bu, 0x9B5F80u,
                   0x9B5EA3u, 0x9B5EC5u, 0x9B5DCBu, 0x9B5EE0u, 0x9B5E01u } },
    { 0x4CEF1Cu, { 0x4CECCBu, 0x4CECEBu, 0x4CED0Bu, 0x4CECEBu, 0x4CEEE0u,
                   0x4CEE03u, 0x4CEE25u, 0x4CED2Bu, 0x4CEE40u, 0x4CED61u } },
    { 0xA5DFFCu, { 0xA5DDABu, 0xA5DDCBu, 0xA5DDEBu, 0xA5DDCBu, 0xA5DFC0u,
                   0xA5DEE3u, 0xA5DF05u, 0xA5DE0Bu, 0xA5DF20u, 0xA5DE41u } },
    { 0x52C62Cu, { 0x52C3DBu, 0x52C3FBu, 0x52C41Bu, 0x52C3FBu, 0x52C5F0u,
                   0x52C513u, 0x52C535u, 0x52C43Bu, 0x52C550u, 0x52C471u } },
    { 0x6B18CCu, { 0x6B167Bu, 0x6B169Bu, 0x6B16BBu, 0x6B169Bu, 0x6B1890u,
                   0x6B17B3u, 0x6B17D5u, 0x6B16DBu, 0x6B17F0u, 0x6B1711u } },
    { 0xB55018u, { 0xB54DADu, 0xB54DDAu, 0xB54E07u, 0xB54DDAu, 0xB54FA9u,
                   0xB54FB5u, 0xB54EFDu, 0xB54E34u, 0xB54F17u, 0xB54E55u } },
};

static const char *k_ja_block_font[10] = {
    "FOT-NewRodinPro-DB.otf",   /* Font01 */
    "FOT-NewCezannePro-B.otf",  /* Font02 */
    "FOT-NewRodinPro-DB.otf",   /* Font03 */
    "FOT-NewCezannePro-B.otf",  /* Font04 */
    "FOT-NewRodinPro-DB.otf",   /* Font05 */
    "FOT-NewCezannePro-B.otf",  /* Font06 */
    "SE-ALPSTN__.TTF",          /* Font07: NOT in font_ja.bundle */
    "PIXELREMASTERFONT.ttf",    /* Font08: lacks Latin accents */
    "Arial.ttf",                /* Font09: Unity builtin */
    "sqex-MonoSix.ttf",         /* Font10: NOT in font_ja.bundle */
};

static const char *font_of_block(const ja_font_table_t *jt, uint32_t target)
{
    for (int i = 0; i < 10; i++)
        if (jt->blocks[i] == target) return k_ja_block_font[i];
    return NULL;
}

static int served_by_ja_bundle_with_accents(const char *font)
{
    if (!font) return 0;
    return !strcmp(font, "FOT-NewRodinPro-DB.otf") ||
           !strcmp(font, "FOT-NewCezannePro-B.otf") ||
           !strcmp(font, "Arial.ttf");
}

static void test_ja_bundle_coverage(void)
{
    for (int g = 0; g < 6; g++) {
        const w64_wide_font_module_t *m = &g_wide_font_mods[g];
        const ja_font_table_t *jt = &k_ja_tables[g];
        uint8_t *img = calloc(1, m->size_of_image);
        check(img != NULL, "coverage: image allocated");
        if (!img) continue;
        memset(img, 0xCC, m->size_of_image);
        /* Seed the full Ja jump table (Font01..Font10), all patched sites and code patches. */
        for (int i = 0; i < 10; i++) put32(img, jt->ja_tbl + (uint32_t)i * 4, jt->blocks[i]);
        for (int i = 0; i < m->n_sites; i++) memcpy(img + m->sites[i].rva, m->sites[i].now, 4);
        for (int i = 0; i < m->n_patches; i++) memcpy(img + m->patches[i].rva, m->patches[i].now, m->patches[i].len);

        log_reset();
        int r = w64_wide_font_apply_table(&g_wide_font_table, img, m->size_of_image,
                                          m->time_date_stamp, m->size_of_image, 1);
        int ok = (r == 1);
        for (int i = 0; i < 10; i++) {
            uint32_t target = get32(img, jt->ja_tbl + (uint32_t)i * 4);
            const char *font = font_of_block(jt, target);
            if (!served_by_ja_bundle_with_accents(font)) {
                printf("    FF%d Font%02d -> %#x (%s) is NOT served by font_ja.bundle with Latin accents\n",
                       g + 1, i + 1, target, font ? font : "unknown");
                ok = 0;
            }
        }
        char what[256];
        snprintf(what, sizeof what,
                 "FF%d coverage: every Font01..Font10 after patching is in font_ja.bundle (with accents) or builtin Arial.ttf",
                 g + 1);
        check(ok, what);
        free(img);
    }
}

/* ------------------------------------------------------------------ InitializeUniTask no parallel font_ja */

static int32_t sget32(const uint8_t *img, uint32_t rva)
{
    int32_t v;
    memcpy(&v, img + rva, 4);
    return v;
}

static uint32_t k_unitask_base[6] = {
    0x9BE120u, 0x4DCDE0u, 0xA65EF0u, 0x53A420u, 0x6BB860u, 0x627400u
};

/* Decode the patched InitializeUniTask stub and verify that for every Language (1..12),
 * UniTask.WhenAll never launches two tasks that resolve to font_ja.bundle. */
static void test_unitask_no_parallel_ja(void)
{
    for (int g = 0; g < 6; g++) {
        const w64_wide_font_module_t *m = &g_wide_font_mods[g];
        uint32_t base = k_unitask_base[g];
        uint8_t *img = real_image(m, -1, -1);
        check(img != NULL, "unitask: image allocated");
        if (!img) continue;

        log_reset();
        int r = w64_wide_font_apply_table(&g_wide_font_table, img, m->size_of_image,
                                          m->time_date_stamp, m->size_of_image, 1);
        int ok = (r == 1);

        /* 1) en_start (+0x1FE): jmp en_end (+0x2AB) */
        uint32_t en_start = base + 0x1FEu;
        uint32_t en_end   = base + 0x2ABu;
        if (img[en_start] != 0xE9 || en_start + 5u + (uint32_t)sget32(img, en_start + 1u) != en_end)
            ok = 0;

        /* 2) skip_check (+0x2E0): jmp stub (+0x203), followed by 6 NOPs */
        uint32_t skip = base + 0x2E0u;
        uint32_t stub = base + 0x203u;
        if (img[skip] != 0xE9 || (uint32_t)((int64_t)(skip + 5u) + sget32(img, skip + 1u)) != stub)
            ok = 0;
        for (int i = 5; i < 11; i++)
            if (img[skip + (uint32_t)i] != 0x90) ok = 0;

        /* 3) stub (+0x203): cmp eax,12; je +0x389; dec eax; cmp eax,5; jbe +0x389; jmp +0x2EB */
        uint32_t target_skip = base + 0x389u;
        uint32_t target_load = base + 0x2EBu;
        if (img[stub + 0] != 0x83 || img[stub + 1] != 0xF8 || img[stub + 2] != 0x0C) ok = 0;
        if (img[stub + 3] != 0x0F || img[stub + 4] != 0x84 || stub + 9u + (uint32_t)sget32(img, stub + 5) != target_skip) ok = 0;
        if (img[stub + 9] != 0xFF || img[stub + 10] != 0xC8) ok = 0;
        if (img[stub + 11] != 0x83 || img[stub + 12] != 0xF8 || img[stub + 13] != 0x05) ok = 0;
        if (img[stub + 14] != 0x0F || img[stub + 15] != 0x86 || stub + 20u + (uint32_t)sget32(img, stub + 16) != target_skip) ok = 0;
        if (img[stub + 20] != 0xE9 || stub + 25u + (uint32_t)sget32(img, stub + 21) != target_load) ok = 0;

        /* 4) Simulate every Language 1..12: count how many parallel tasks hit font_ja.bundle */
        for (uint32_t lang = 1; lang <= 12; lang++) {
            int ja_loads = 1; /* task 1 is always font_ja */
            /* task 2 (font_en) is always jumped over by en_start -> en_end */
            uint32_t eax = lang;
            int skip_lang = (eax == img[stub + 2]) || ((eax - 1u) <= img[stub + 13]);
            if (!skip_lang) {
                /* Ko(7), Zht(8), Zhc(9), Ru(10), Th(11) are distinct bundles */
                int is_latin = (lang >= 2 && lang <= 6) || lang == 12;
                if (lang == 1 || is_latin) ja_loads++;
            }
            if (ja_loads != 1) ok = 0;
            /* Non-Latin languages must still load their own bundle */
            if (lang >= 7 && lang <= 11 && skip_lang) ok = 0;
        }

        char what[256];
        snprintf(what, sizeof what,
                 "FF%d unitask: font_ja.bundle never loads twice in parallel (Ja/En/Fr/It/De/Es/Pt=1, Ko/Zht/Zhc/Ru/Th=distinct)",
                 g + 1);
        check(ok, what);
        free(img);
    }
}

/* ------------------------------------------------------------------ value + main */

int main(void)
{
    /* The option is read once, so put it on before anything asks. The pure path and
     * table functions below also take the on/off value explicitly. */
    env_put("1");

    check(w64_wide_font_value("1") == 1, "value: \"1\" is on");
    check(w64_wide_font_value("0") == 0 && w64_wide_font_value("") == 0 && w64_wide_font_value(NULL) == 0,
          "value: \"0\", empty and unset are off");
    check(w64_wide_font_value("yes") == 0 && w64_wide_font_value(" 1") == 0 && w64_wide_font_value("11") == 0 &&
          w64_wide_font_value("true") == 0, "value: anything but exactly \"1\" is off");
    check(w64_wide_font_enabled() == 1, "enabled: W64_WIDE_FONT=1 reads on");

    test_paths();

    /* Before any module was patched, the in-place redirect (w64_host_path) does
     * nothing even with the option on: an unknown game version stays untouched. */
    {
        char p[256];
        snprintf(p, sizeof p, "/x/font_en.bundle");
        w64_wide_font_apply_path(p, sizeof p);
        check(!strcmp(p, "/x/font_en.bundle"), "before any patch: font_en.bundle is not redirected");
    }

    test_invented();
    test_apply_logging();
    for (int g = 0; g < 6; g++) test_real_game(g);
    test_hand_values();
    test_ja_bundle_coverage();
    test_unitask_no_parallel_ja();

    /* After a successful patch (the cases above), the in-place redirect serves the
     * Japanese bundle for the Latin names only. */
    {
        char p[256];
        snprintf(p, sizeof p, "/x/font_fr.bundle");
        w64_wide_font_apply_path(p, sizeof p);
        check(!strcmp(p, "/x/font_ja.bundle"), "after a patch: font_fr.bundle is redirected in place");
        snprintf(p, sizeof p, "/x/font_ja.bundle");
        w64_wide_font_apply_path(p, sizeof p);
        check(!strcmp(p, "/x/font_ja.bundle"), "after a patch: font_ja.bundle stays");
        snprintf(p, sizeof p, "/x/font_ko.bundle");
        w64_wide_font_apply_path(p, sizeof p);
        check(!strcmp(p, "/x/font_ko.bundle"), "after a patch: font_ko.bundle is not redirected");
    }

    printf("%d checks, %d failed\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}

