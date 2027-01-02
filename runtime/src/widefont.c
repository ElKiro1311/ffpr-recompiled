/*
 * widefont.c - the wide (Japanese) font option (widefont.h).
 *
 * FontManager.CreateFontParameter(FontType, Language) picks the font name from a
 * switch on the language (FF1 RVA 0x9B5C70; the same code in II to VI at the RVAs in
 * the tables below), then a switch on the font type. The language switch is a jump
 * table of 12 entries (Language Ja=1 .. Pt=12, entry = language-1) whose entries are
 * the RVAs of the cases, relative to the image base. Pointing the six Latin entries
 * (En, Fr, It, De, Es, Pt) at the Japanese case makes CreateFontParameter return the
 * Japanese font name for those languages, and nothing else changes: the Language it
 * stores in the FontParameter is still the game's language, and no other switch in
 * the game sees a different language.
 *
 * In Japanese, three FontType entries do not work with Latin languages served from
 * font_ja.bundle:
 *   - Font07 (6) asks for SE-ALPSTN__.TTF, which is not in font_ja.bundle.
 *   - Font08 (7) asks for PIXELREMASTERFONT.ttf, which has almost no accents and no
 *     Ñ/¿/¡ (checked in the bundle cmap tables).
 *   - Font10 (9) asks for sqex-MonoSix.ttf, which is not in font_ja.bundle.
 * FontManager.Initialize only loads Arial.ttf via Resources.GetBuiltinResource; any
 * other font name not found in CacheFontList leaves FontParameter.FontInstance null.
 * Redirecting font_en.bundle and the other Latin bundles to font_ja.bundle meant
 * SE-ALPSTN__ and sqex-MonoSix were never loaded, leaving Font07 and Font10 null
 * (repeated NullReferenceException on boot, white screen before the title).
 * All three Japanese entries (Font07, Font08, Font10) are therefore pointed at the
 * Font01 block (FOT-NewRodinPro-DB.otf, line space 0.73), which is in font_ja.bundle
 * and covers every Latin accent. Font01 to Font06 already map to FOT-NewRodinPro-DB
 * or FOT-NewCezannePro-B (both in font_ja.bundle with full Latin accents), and
 * Font09 / Default stay on Unity's builtin Arial.ttf.
 *
 * FontLoader reads "<streamingAssets>/font_<language>.bundle" and stores the fonts by
 * the name inside the bundle. FontManager.<InitializeUniTask>d__15.MoveNext runs
 * font_ja, font_en and (when the language is neither Ja nor En) font_<lang> in
 * parallel via UniTask.WhenAll. If font_en or font_<lang> is redirected to
 * font_ja.bundle while font_ja is also loading in parallel, Unity refuses the
 * duplicate AssetBundle.LoadFromMemoryAsync request (get_assetBundle returns null)
 * and LoadAssetBundleUniTask throws NullReferenceException before FontManager finishes
 * initializing. The three code patches per game below patch InitializeUniTask (same
 * relative layout in FF1..FF6, zero relocations, zero internal jumps into the
 * skipped block) so that:
 *   - en_start (base + 0x1FE, 5 B): jumps over the font_en load to en_end (+0x2AB).
 *   - stub (base + 0x203, 25 B, dead code inside the skipped block): checks eax
 *     (SystemConfig.Instance.Language); skips font_<lang> (-> +0x389, UniTask.WhenAll)
 *     for Ja(1)..Es(6) and Pt(12), and jumps to +0x2EB for Ko/Zht/Zhc/Ru/Th.
 *   - skip_check (base + 0x2E0, 11 B): jumps to stub (+0x203), padded with 6 NOPs.
 * w64_host_path still serves font_ja.bundle for the six Latin bundle names once a
 * module was patched, so any sequential load path stays consistent as well.
 *
 * Every site and code patch below was read from the game's own GameAssembly.dll
 * (Steam builds in the tables) and checked to hold no relocation, so the bytes
 * expected here are the bytes in the relocated image. The test
 * (tools/test_wide_font.c) writes them into a made-up image of the real size and
 * checks the change and the refusal.
 */
#include "w64.h"
#include "widefont.h"
#include <ctype.h>
#include <string.h>

int w64_wide_font_value(const char *v)
{
    return v && !strcmp(v, "1");
}

static int g_enabled = -1;               /* -1: not read yet */
static int g_applied;                    /* a module was patched in this startup */

int w64_wide_font_enabled(void)
{
    if (g_enabled < 0) {
        const char *v = getenv("W64_WIDE_FONT");
        g_enabled = w64_wide_font_value(v);
        if (v && *v && !g_enabled && strcmp(v, "0"))
            w64_log("[widefont] W64_WIDE_FONT=%s: not 1; the wide font stays off", v);
    }
    return g_enabled;
}

int w64_wide_font_option(void) { return w64_wide_font_enabled(); }

/* ------------------------------------------------------------------ paths */

static int lower_is(const char *s, const char *word, size_t n)
{
    for (size_t i = 0; i < n; i++)
        if (tolower((unsigned char)s[i]) != word[i]) return 0;
    return 1;
}

static int latino_bundle(const char *base)
{
    static const char *lat[] = { "en", "fr", "it", "de", "es", "pt" };
    if (strlen(base) != 14) return 0;    /* font_xx.bundle */
    if (!lower_is(base, "font_", 5) || !lower_is(base + 7, ".bundle", 7)) return 0;
    for (size_t i = 0; i < sizeof lat / sizeof lat[0]; i++)
        if (lower_is(base + 5, lat[i], 2)) return 1;
    return 0;
}

static const char *base_name_of(const char *path)
{
    const char *b = path;
    for (const char *p = path; *p; p++) if (*p == '/' || *p == '\\') b = p + 1;
    return b;
}

int w64_wide_font_redirect(const char *path, char *out, size_t cap, int enabled)
{
    if (!out || !cap) return 0;
    out[0] = 0;
    if (!path) return 0;
    const char *base = base_name_of(path);
    if (enabled && latino_bundle(base)) {
        size_t pre = (size_t)(base - path);
        if (pre + 14 + 1 > cap) { snprintf(out, cap, "%s", path); return 0; }
        memcpy(out, path, pre);
        memcpy(out + pre, "font_ja.bundle", 14);
        out[pre + 14] = 0;
        return 1;
    }
    snprintf(out, cap, "%s", path);
    return 0;
}

void w64_wide_font_apply_path(char *path, size_t cap)
{
    if (!path || !g_applied || !w64_wide_font_enabled()) return;
    char *base = (char *)base_name_of(path);
    size_t pre = (size_t)(base - path);
    if (pre + 14 + 1 > cap) return;
    if (latino_bundle(base)) memcpy(base, "font_ja.bundle", 14);
}

/* ------------------------------------------------------------------ the game's tables */

/* A jump-table entry is the RVA of its case, little endian. */
#define U32(v) (uint8_t)((v) & 0xFF), (uint8_t)(((v) >> 8) & 0xFF), (uint8_t)(((v) >> 16) & 0xFF), (uint8_t)(((v) >> 24) & 0xFF)
#define SITE(rva, nowv, putv) { (rva), { U32(nowv) }, { U32(putv) } }
/* Language case entries: En, Fr, It, De, Es, Pt -> the Ja case. Then the Japanese
 * Font07 (SE-ALPSTN__), Font08 (PIXELREMASTERFONT) and Font10 (sqex-MonoSix) entries
 * -> the Font01 block (FOT-NewRodinPro-DB). */

static const w64_wide_font_site_t g_sites_1[] = {
    SITE(0x9B5F90, 0x9B5DEB, 0x9B5D55), SITE(0x9B5F94, 0x9B5E21, 0x9B5D55),
    SITE(0x9B5F98, 0x9B5E57, 0x9B5D55), SITE(0x9B5F9C, 0x9B5E6D, 0x9B5D55),
    SITE(0x9B5FA0, 0x9B5E7F, 0x9B5D55), SITE(0x9B5FB8, 0x9B5F40, 0x9B5D55),
    SITE(0x9B5FD4, 0x9B5EC5, 0x9B5D6B), SITE(0x9B5FD8, 0x9B5DCB, 0x9B5D6B),
    SITE(0x9B5FE0, 0x9B5E01, 0x9B5D6B),
};
static const w64_wide_font_site_t g_sites_2[] = {
    SITE(0x4CEEF0, 0x4CED4B, 0x4CECB5), SITE(0x4CEEF4, 0x4CED81, 0x4CECB5),
    SITE(0x4CEEF8, 0x4CEDB7, 0x4CECB5), SITE(0x4CEEFC, 0x4CEDCD, 0x4CECB5),
    SITE(0x4CEF00, 0x4CEDDF, 0x4CECB5), SITE(0x4CEF18, 0x4CEEA0, 0x4CECB5),
    SITE(0x4CEF34, 0x4CEE25, 0x4CECCB), SITE(0x4CEF38, 0x4CED2B, 0x4CECCB),
    SITE(0x4CEF40, 0x4CED61, 0x4CECCB),
};
static const w64_wide_font_site_t g_sites_3[] = {
    SITE(0xA5DFD0, 0xA5DE2B, 0xA5DD95), SITE(0xA5DFD4, 0xA5DE61, 0xA5DD95),
    SITE(0xA5DFD8, 0xA5DE97, 0xA5DD95), SITE(0xA5DFDC, 0xA5DEAD, 0xA5DD95),
    SITE(0xA5DFE0, 0xA5DEBF, 0xA5DD95), SITE(0xA5DFF8, 0xA5DF80, 0xA5DD95),
    SITE(0xA5E014, 0xA5DF05, 0xA5DDAB), SITE(0xA5E018, 0xA5DE0B, 0xA5DDAB),
    SITE(0xA5E020, 0xA5DE41, 0xA5DDAB),
};
static const w64_wide_font_site_t g_sites_4[] = {
    SITE(0x52C600, 0x52C45B, 0x52C3C5), SITE(0x52C604, 0x52C491, 0x52C3C5),
    SITE(0x52C608, 0x52C4C7, 0x52C3C5), SITE(0x52C60C, 0x52C4DD, 0x52C3C5),
    SITE(0x52C610, 0x52C4EF, 0x52C3C5), SITE(0x52C628, 0x52C5B0, 0x52C3C5),
    SITE(0x52C644, 0x52C535, 0x52C3DB), SITE(0x52C648, 0x52C43B, 0x52C3DB),
    SITE(0x52C650, 0x52C471, 0x52C3DB),
};
static const w64_wide_font_site_t g_sites_5[] = {
    SITE(0x6B18A0, 0x6B16FB, 0x6B1665), SITE(0x6B18A4, 0x6B1731, 0x6B1665),
    SITE(0x6B18A8, 0x6B1767, 0x6B1665), SITE(0x6B18AC, 0x6B177D, 0x6B1665),
    SITE(0x6B18B0, 0x6B178F, 0x6B1665), SITE(0x6B18C8, 0x6B1850, 0x6B1665),
    SITE(0x6B18E4, 0x6B17D5, 0x6B167B), SITE(0x6B18E8, 0x6B16DB, 0x6B167B),
    SITE(0x6B18F0, 0x6B1711, 0x6B167B),
};
static const w64_wide_font_site_t g_sites_6[] = {
    SITE(0xB54FEC, 0xB54E40, 0xB54D98), SITE(0xB54FF0, 0xB54E61, 0xB54D98),
    SITE(0xB54FF4, 0xB54E82, 0xB54D98), SITE(0xB54FF8, 0xB54E97, 0xB54D98),
    SITE(0xB54FFC, 0xB54EA8, 0xB54D98), SITE(0xB55014, 0xB54F6F, 0xB54D98),
    SITE(0xB55030, 0xB54EFD, 0xB54DAD), SITE(0xB55034, 0xB54E34, 0xB54DAD),
    SITE(0xB5503C, 0xB54E55, 0xB54DAD),
};

/* InitializeUniTask patches (same relative layout in FF1..FF6): skip parallel
 * font_en load and skip font_<lang> for Ja(1)..Es(6) and Pt(12). */
static const uint8_t k_en_now[5]   = { 0x4D, 0x8B, 0x75, 0x30, 0xC7 };
static const uint8_t k_en_put[5]   = { 0xE9, 0xA8, 0x00, 0x00, 0x00 };
static const uint8_t k_skip_now[11] = { 0xFF, 0xC8, 0x83, 0xF8, 0x01, 0x0F, 0x86, 0x9E, 0x00, 0x00, 0x00 };
static const uint8_t k_skip_put[11] = { 0xE9, 0x1E, 0xFF, 0xFF, 0xFF, 0x90, 0x90, 0x90, 0x90, 0x90, 0x90 };
static const uint8_t k_stub_put[25] = {
    0x83, 0xF8, 0x0C,                         /* cmp eax, 12 (Pt) */
    0x0F, 0x84, 0x7D, 0x01, 0x00, 0x00,       /* je  +0x389 (UniTask.WhenAll) */
    0xFF, 0xC8,                               /* dec eax */
    0x83, 0xF8, 0x05,                         /* cmp eax, 5 (Ja..Es) */
    0x0F, 0x86, 0x72, 0x01, 0x00, 0x00,       /* jbe +0x389 (UniTask.WhenAll) */
    0xE9, 0xCF, 0x00, 0x00, 0x00,             /* jmp +0x2EB (load font_<lang>) */
};

static const uint8_t k_stub_now_1[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0x76, 0x2E, 0x89, 0x01, 0xE8, 0xF1,
};
static const uint8_t k_stub_now_2[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0x66, 0x4E, 0xD9, 0x01, 0xE8, 0x21,
};
static const uint8_t k_stub_now_3[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0x3E, 0x96, 0x88, 0x01, 0xE8, 0x31,
};
static const uint8_t k_stub_now_4[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0xB6, 0x59, 0xD6, 0x01, 0xE8, 0x31,
};
static const uint8_t k_stub_now_5[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0x4E, 0xD2, 0xD4, 0x01, 0xE8, 0x51,
};
static const uint8_t k_stub_now_6[25] = {
    0x85, 0xE0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x48, 0x8D, 0x95, 0xE0,
    0x00, 0x00, 0x00, 0x48, 0x8B, 0x0D, 0x5E, 0x15, 0xFC, 0x01, 0xE8, 0x91,
};

#define INIT_PATCHES(base, stub_now) { \
    { (base) + 0x1FEu, 5,  k_en_now,   k_en_put }, \
    { (base) + 0x203u, 25, (stub_now), k_stub_put }, \
    { (base) + 0x2E0u, 11, k_skip_now, k_skip_put }, \
}

static const w64_wide_font_patch_t g_patches_1[] = INIT_PATCHES(0x9BE120u, k_stub_now_1);
static const w64_wide_font_patch_t g_patches_2[] = INIT_PATCHES(0x4DCDE0u, k_stub_now_2);
static const w64_wide_font_patch_t g_patches_3[] = INIT_PATCHES(0xA65EF0u, k_stub_now_3);
static const w64_wide_font_patch_t g_patches_4[] = INIT_PATCHES(0x53A420u, k_stub_now_4);
static const w64_wide_font_patch_t g_patches_5[] = INIT_PATCHES(0x6BB860u, k_stub_now_5);
static const w64_wide_font_patch_t g_patches_6[] = INIT_PATCHES(0x627400u, k_stub_now_6);

static const w64_wide_font_module_t g_wide_font_mods[] = {
    { "GameAssembly.dll", 0x67A0AAFAu, 0x2491000u, g_sites_1, 9, g_patches_1, 3 },
    { "GameAssembly.dll", 0x67A0CCF0u, 0x24B3000u, g_sites_2, 9, g_patches_2, 3 },
    { "GameAssembly.dll", 0x67A0DA4Eu, 0x2538000u, g_sites_3, 9, g_patches_3, 3 },
    { "GameAssembly.dll", 0x67A0E8C7u, 0x24E5000u, g_sites_4, 9, g_patches_4, 3 },
    { "GameAssembly.dll", 0x67A168BDu, 0x2667000u, g_sites_5, 9, g_patches_5, 3 },
    { "GameAssembly.dll", 0x68076999u, 0x2868000u, g_sites_6, 9, g_patches_6, 3 },
};

static const w64_wide_font_table_t g_wide_font_table = { g_wide_font_mods, 6 };

/* ------------------------------------------------------------------ applying */

/* State of one startup, so that w64_wide_font_apply logs one line at most even
 * though it is called per module (as in walk.c). */
static struct {
    int started;
    int logged;
    uint32_t time_date_stamp;
    uint32_t size_of_image;
} g_once;

static int table_matches(const w64_wide_font_table_t *tab, uint32_t time_date_stamp, uint32_t size_of_image)
{
    if (!tab || !tab->mods) return 0;
    for (int i = 0; i < tab->n_mods; i++)
        if (tab->mods[i].time_date_stamp == time_date_stamp && tab->mods[i].size_of_image == size_of_image) return 1;
    return 0;
}

int w64_wide_font_apply_table(const w64_wide_font_table_t *tab, uint8_t *img, size_t size,
                              uint32_t time_date_stamp, uint32_t size_of_image, int enabled)
{
    if (!enabled) return 0;
    if (!img || !tab || !tab->mods) {
        w64_log("[widefont] no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                time_date_stamp, size_of_image);
        return -1;
    }
    const w64_wide_font_module_t *m = NULL;
    for (int i = 0; i < tab->n_mods; i++)
        if (tab->mods[i].time_date_stamp == time_date_stamp && tab->mods[i].size_of_image == size_of_image) {
            m = &tab->mods[i];
            break;
        }
    if (!m) {
        w64_log("[widefont] no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                time_date_stamp, size_of_image);
        return -1;
    }
    const char *name = m->name ? m->name : "?";
    if (!m->sites || m->n_sites <= 0) {
        w64_log("[widefont] %s has no sites in the table; nothing changed", name);
        return -1;
    }
    if (size < (size_t)size_of_image) {
        w64_log("[widefont] %s: image is %llu bytes, less than its SizeOfImage %#x; nothing changed",
                name, (unsigned long long)size, (unsigned)size_of_image);
        return -1;
    }
    /* All or nothing. */
    for (int i = 0; i < m->n_sites; i++) {
        const w64_wide_font_site_t *s = &m->sites[i];
        if ((uint64_t)s->rva + 4 > size_of_image) {
            w64_log("[widefont] %s: site %d (RVA %#x) is outside the image; nothing changed", name, i, s->rva);
            return -1;
        }
        if (memcmp(img + s->rva, s->now, 4) != 0) {
            w64_log("[widefont] %s: RVA %#x does not hold the expected bytes; nothing changed", name, s->rva);
            return -1;
        }
    }
    for (int i = 0; i < m->n_patches; i++) {
        const w64_wide_font_patch_t *p = &m->patches[i];
        if (!p->now || !p->put || (uint64_t)p->rva + p->len > size_of_image) {
            w64_log("[widefont] %s: patch %d (RVA %#x) is outside the image; nothing changed", name, i, p->rva);
            return -1;
        }
        if (memcmp(img + p->rva, p->now, p->len) != 0) {
            w64_log("[widefont] %s: RVA %#x does not hold the expected bytes; nothing changed", name, p->rva);
            return -1;
        }
    }
    int changed = 0;
    for (int i = 0; i < m->n_sites; i++) {
        const w64_wide_font_site_t *s = &m->sites[i];
        if (memcmp(img + s->rva, s->put, 4) != 0) changed++;
        memcpy(img + s->rva, s->put, 4);
    }
    int pchanged = 0;
    for (int i = 0; i < m->n_patches; i++) {
        const w64_wide_font_patch_t *p = &m->patches[i];
        if (memcmp(img + p->rva, p->put, p->len) != 0) pchanged++;
        memcpy(img + p->rva, p->put, p->len);
    }
    g_applied = 1;
    w64_log("[widefont] wide font on: %d sites and %d code patches changed in %s (Japanese case for en/fr/it/de/es/pt, Font07/08/10 to FOT-NewRodinPro-DB, single font_ja load)",
            changed, pchanged, name);
    return 1;
}

int w64_wide_font_apply(uint8_t *img, size_t size, uint32_t time_date_stamp, uint32_t size_of_image, int enabled)
{
    if (!enabled) return 0;
    if (!g_once.started) {
        g_once.started = 1;
        g_once.logged = 0;
    }
    if (g_once.logged) return -1;
    if (!table_matches(&g_wide_font_table, time_date_stamp, size_of_image)) {
        /* Maybe a later module is the one in the table: stay quiet for now. */
        g_once.time_date_stamp = time_date_stamp;
        g_once.size_of_image = size_of_image;
        return -1;
    }
    g_once.logged = 1;
    int r = w64_wide_font_apply_table(&g_wide_font_table, img, size, time_date_stamp, size_of_image, enabled);
    return r == 1 ? 0 : -1;
}

void w64_wide_font_done(void)
{
    if (!g_once.started) return;
    if (!g_once.logged)
        w64_log("[widefont] wide font on: no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                g_once.time_date_stamp, g_once.size_of_image);
    g_once.started = 0;
    g_once.logged = 0;
}

