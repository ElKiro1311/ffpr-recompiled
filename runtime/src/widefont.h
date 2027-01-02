/*
 * widefont.h - the wide (Japanese) font option: font_ja.bundle served for the Latin
 * bundles, and FontManager.CreateFontParameter taking the Japanese branch for the
 * Latin languages (widefont.c). Off unless the player turns it on.
 *
 * W64_WIDE_FONT: unset, empty or "0" = off (the factory default); "1" = on; anything
 * else = off, with one line in the log when the value is first read.
 *
 * Serving font_ja.bundle alone is not enough: FontLoader stores each font by the name
 * inside the bundle (FOT-NewRodinPro-DB, FOT-NewCezannePro-B, PIXELREMASTERFONT), while
 * CreateFontParameter asks the Latin names (SE-ALPSTN__, sqex-MonoSix, SE-ALPSCB__) for
 * en/fr/it/de/es/pt. So the language switch of CreateFontParameter is also pointed at
 * its Japanese case, in the loaded module, for those six languages only. The game's
 * text and voice language do not change: only this switch inside CreateFontParameter.
 *
 * In Japanese, Font07 (SE-ALPSTN__.TTF) and Font10 (sqex-MonoSix.ttf) are not in
 * font_ja.bundle, and Font08 (PIXELREMASTERFONT.ttf) has almost no accents or ñ/¿/¡.
 * With the Latin bundles redirected to font_ja.bundle, FontManager.Initialize would
 * leave Font07 and Font10 null (only Arial.ttf is loaded as a builtin resource). So
 * all three Japanese entries (Font07, Font08, Font10) are pointed at the
 * FOT-NewRodinPro-DB block instead: every font name requested is inside font_ja.bundle
 * (with full Latin accents) or is Unity's builtin Arial.ttf. As a side effect,
 * genuine Japanese with the option on also gets FOT-NewRodinPro-DB for Font07/08/10.
 *
 * All or nothing, as in walk.c: a module is named by its PE TimeDateStamp and
 * SizeOfImage, and if it is not in the table, or one site does not hold the expected
 * bytes, no byte is changed. The bundle redirect follows the same rule: it only
 * happens once a module has actually been patched in this startup, so an unknown
 * game version keeps both the Latin font and the Latin bundle.
 *
 * FontManager.<InitializeUniTask>d__15.MoveNext loads font_ja, font_en and (when the
 * language is neither Ja nor En) font_<lang> in parallel via UniTask.WhenAll. With
 * Latin bundles redirected to font_ja.bundle, two or three parallel tasks call
 * AssetBundle.LoadFromMemoryAsync on the same AssetBundle (CAB-*) before the first
 * one calls Unload(false). Unity returns null for the duplicate request, and
 * FontLoader.<LoadAssetBundleUniTask>d__4.MoveNext raises NullReferenceException
 * (white screen at 60 fps). So each module entry also carries three code patches in
 * InitializeUniTask that skip the parallel font_en load and skip font_<lang> for
 * Ja/En/Fr/It/De/Es/Pt (leaving Ko/Zht/Zhc/Ru/Th loading their own distinct bundle).
 */
#pragma once
#include <stddef.h>
#include <stdint.h>

typedef struct {
    uint32_t rva;                        /* address inside the module */
    uint8_t now[4];                      /* bytes it has now (a jump-table entry) */
    uint8_t put[4];                      /* bytes it must have with the option on */
} w64_wide_font_site_t;

typedef struct {
    uint32_t rva;                        /* address inside the module */
    uint8_t len;                         /* number of bytes to check and replace */
    const uint8_t *now;                  /* expected original bytes */
    const uint8_t *put;                  /* replacement bytes with the option on */
} w64_wide_font_patch_t;

typedef struct {
    const char *name;
    uint32_t time_date_stamp;            /* PE TimeDateStamp */
    uint32_t size_of_image;              /* PE SizeOfImage */
    const w64_wide_font_site_t *sites;
    int n_sites;
    const w64_wide_font_patch_t *patches;
    int n_patches;
} w64_wide_font_module_t;

typedef struct {
    const w64_wide_font_module_t *mods;
    int n_mods;
} w64_wide_font_table_t;

/* 1 only for the exact value "1"; 0 for "0", "", NULL or anything else. No log. */
int w64_wide_font_value(const char *v);

/* The option from W64_WIDE_FONT, read once and kept. An invalid value is logged once. */
int w64_wide_font_enabled(void);
int w64_wide_font_option(void);          /* same value, for modules.c */

/* Copies `path` into `out`, replacing the file name font_<latino>.bundle
 * (en, fr, it, de, es, pt; any case) with font_ja.bundle when `enabled` is set.
 * Returns 1 when it redirected, 0 when the path is copied unchanged. */
int w64_wide_font_redirect(const char *path, char *out, size_t cap, int enabled);

/* In place: the same replacement on a host path already built, if the option is on
 * and a module was patched in this startup. font_ja.bundle has the same length as
 * the Latin names, so nothing moves. */
void w64_wide_font_apply_path(char *path, size_t cap);

/* Changes the jump-table entries of the game's own table in `img` when `enabled`.
 * Called once for every module as it is mapped; logs at most one line for the whole
 * startup (w64_wide_font_done closes it). Returns 0 when it changed them or when
 * there was nothing to do, -1 when it refused (module not in the table, or a site
 * does not hold the expected bytes). */
int w64_wide_font_apply(uint8_t *img, size_t size, uint32_t time_date_stamp, uint32_t size_of_image, int enabled);

/* Closes the startup: if w64_wide_font_apply was called and no module matched the
 * table, writes the one line that says so. Then forgets this startup. */
void w64_wide_font_done(void);

/* The same with an explicit table (test_wide_font.c); it logs the reason on every
 * refusal. 1 when it changed the bytes, 0 when disabled, -1 when it refused. */
int w64_wide_font_apply_table(const w64_wide_font_table_t *tab, uint8_t *img, size_t size,
                              uint32_t time_date_stamp, uint32_t size_of_image, int enabled);
