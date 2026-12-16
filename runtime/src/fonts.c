/*
 * fonts.c - the fonts of C:\Windows\Fonts.
 *
 * Unity looks there, by family name, for the characters that a game's own font lacks: first in Arial, then in
 * a fixed list of others. At start the runtime writes copies of fonts of this system, with a new 'name' table, into
 * W64_FONT_DIR, which all the games share (without it, <user dir>/C/Windows/Fonts):
 *   Arial                  Roboto on Android, DejaVu on Linux. Unity's built-in font is this one too
 *   Arial Unicode MS       symbols: the arrows and musical notes of FF VI, which the Arial of Windows has
 *   Microsoft Sans Serif   Thai
 *   Microsoft YaHei        Chinese, Japanese and Korean (every language names the others in its options)
 */
#define _GNU_SOURCE
#include "w64.h"
#include <fcntl.h>
#include <strings.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

static uint16_t be16(const uint8_t *p) { return (uint16_t)(p[0] << 8 | p[1]); }
static uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3]; }
static void pbe16(uint8_t *p, uint16_t v) { p[0] = (uint8_t)(v >> 8); p[1] = (uint8_t)v; }
static void pbe32(uint8_t *p, uint32_t v) { p[0] = (uint8_t)(v >> 24); p[1] = (uint8_t)(v >> 16); p[2] = (uint8_t)(v >> 8); p[3] = (uint8_t)v; }

/* 'name' table: format 0, ids 1 (family), 2 (subfamily), 4 (full), 6 (PostScript); Windows (3,1,0x409)
 * UTF-16BE and Macintosh (1,0,0) ASCII records. */
static size_t build_name(uint8_t *out, const char *const strs[4])
{
    static const uint16_t ids[4] = { 1, 2, 4, 6 };
    uint16_t count = 8, so = (uint16_t)(6 + 12 * count);
    uint8_t *rec = out + 6, *str = out + so;
    size_t off = 0;
    pbe16(out, 0); pbe16(out + 2, count); pbe16(out + 4, so);
    for (int pass = 0; pass < 2; pass++)                       /* Mac first: records sorted by platform */
        for (int k = 0; k < 4; k++) {
            const char *s = strs[k];
            size_t n = strlen(s), len = pass ? n * 2 : n;
            pbe16(rec, pass ? 3 : 1); pbe16(rec + 2, pass ? 1 : 0); pbe16(rec + 4, pass ? 0x409 : 0);
            pbe16(rec + 6, ids[k]); pbe16(rec + 8, (uint16_t)len); pbe16(rec + 10, (uint16_t)off);
            for (size_t i = 0; i < n; i++) {
                if (pass) { str[off + 2 * i] = 0; str[off + 2 * i + 1] = (uint8_t)s[i]; }
                else str[off + i] = (uint8_t)s[i];
            }
            off += len; rec += 12;
        }
    return so + off;
}

/* One face of a font file or of a collection, with its own tables except 'name'. */
static int write_renamed(const char *src, unsigned face, const char *dst, const char *const strs[4])
{
    int fd = open(src, O_RDONLY);
    struct stat st;
    if (fd < 0 || fstat(fd, &st) || st.st_size < 12) { if (fd >= 0) close(fd); return -1; }
    size_t size = (size_t)st.st_size;
    const uint8_t *b = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (b == MAP_FAILED) return -1;
    uint8_t names[2048], *head = NULL;
    char tmp[1200];
    FILE *o = NULL;
    int r = -1;
    size_t base = 0;
    if (be32(b) == 0x74746366u /* 'ttcf' */) {
        uint32_t faces = be32(b + 8);
        if (faces == 0 || 12 + 4 * (size_t)faces > size) goto out;
        base = be32(b + 12 + 4 * (face < faces ? face : 0));
    }
    if (base + 12 > size) goto out;
    uint32_t ver = be32(b + base);
    uint16_t nt = be16(b + base + 4);
    if (ver != 0x00010000u && ver != 0x74727565u /* 'true' */ && ver != 0x4F54544Fu /* 'OTTO' */) goto out;
    size_t dir = 12 + 16 * (size_t)nt, at = dir;
    if (base + dir > size) goto out;
    memset(names, 0, sizeof names);
    size_t nlen = build_name(names, strs);
    head = malloc(dir);
    memcpy(head, b + base, dir);
    for (int i = 0; i < nt; i++) {
        uint8_t *rec = head + 12 + 16 * i;
        size_t len = be32(rec + 12);
        if (!memcmp(rec, "name", 4)) {
            uint32_t sum = 0;
            for (size_t k = 0; k < nlen; k += 4) sum += be32(names + k);
            pbe32(rec + 4, sum); pbe32(rec + 12, (uint32_t)(len = nlen));
        } else if (be32(rec + 8) + len > size) goto out;
        pbe32(rec + 8, (uint32_t)at);
        at += (len + 3) & ~(size_t)3;
    }
    snprintf(tmp, sizeof tmp, "%s.tmp", dst);
    if (!(o = fopen(tmp, "wb"))) goto out;
    int ok = fwrite(head, 1, dir, o) == dir;
    for (int i = 0; i < nt && ok; i++) {
        const uint8_t *rec = b + base + 12 + 16 * i, *t = b + be32(rec + 8);
        size_t len = be32(rec + 12);
        if (!memcmp(rec, "name", 4)) { t = names; len = nlen; }
        ok = fwrite(t, 1, len, o) == len && fwrite("\0\0\0", 1, -len & 3, o) == (-len & 3);
    }
    ok &= fclose(o) == 0;
    if (ok && !rename(tmp, dst)) r = 0; else unlink(tmp);
out:
    free(head);
    munmap((void *)b, size);
    return r;
}

static const char *first_existing(const char *const *cands)
{
    for (; *cands; cands++) if (access(*cands, R_OK) == 0) return *cands;
    return NULL;
}

char w64_fontdir[1024];

void w64_fonts_init(void)
{
    char p[1300];
    const char *own = getenv("W64_FONT_DIR");
    if (own) snprintf(w64_fontdir, sizeof w64_fontdir, "%s", own);
    else {
        snprintf(p, sizeof p, "%s/C", w64_userdir); mkdir(p, 0777);
        snprintf(p, sizeof p, "%s/C/Windows", w64_userdir); mkdir(p, 0777);
        snprintf(w64_fontdir, sizeof w64_fontdir, "%.1000s/C/Windows/Fonts", w64_userdir);
    }
    mkdir(w64_fontdir, 0777);
    const char *lang = getenv("W64_LANG");
    unsigned cjk = !lang ? 0 : !strncasecmp(lang, "ko", 2) ? 1 : strncasecmp(lang, "zh", 2) ? 0 :      /* faces: ja, ko, zh-Hans, zh-Hant */
                   strstr(lang, "Hant") || strstr(lang, "TW") || strstr(lang, "HK") ? 3 : 2;
    const struct { const char *file, *names[4], *env, *from[6]; unsigned face; } fonts[] = {
        { "arial.ttf", { "Arial", "Regular", "Arial", "ArialMT" }, "W64_FONT_REGULAR",
          { "/system/fonts/RobotoStatic-Regular.ttf", "/system/fonts/Roboto-Regular.ttf", "/system/fonts/DroidSans.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf" } },
        { "arialbd.ttf", { "Arial", "Bold", "Arial Bold", "Arial-BoldMT" }, "W64_FONT_BOLD",
          { "/system/fonts/DroidSans-Bold.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
            "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf" } },
        { "arialuni.ttf", { "Arial Unicode MS", "Regular", "Arial Unicode MS", "ArialUnicodeMS" }, "W64_FONT_SYMBOLS",
          { "/system/fonts/NotoSansSymbols-Regular-Subsetted.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf" } },
        { "micross.ttf", { "Microsoft Sans Serif", "Regular", "Microsoft Sans Serif", "MicrosoftSansSerif" }, "W64_FONT_THAI",
          { "/system/fonts/NotoSansThai-Regular.ttf" } },
        { "msyh.ttf", { "Microsoft YaHei", "Regular", "Microsoft YaHei", "MicrosoftYaHei" }, "W64_FONT_CJK",
          { "/system/fonts/NotoSansCJK-Regular.ttc", "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc" }, cjk },
    };
    for (size_t i = 0; i < sizeof fonts / sizeof *fonts; i++) {
        const char *src = getenv(fonts[i].env);
        struct stat st;
        snprintf(p, sizeof p, "%s/%s", w64_fontdir, fonts[i].file);
        if (!stat(p, &st)) continue;
        if (!src) src = first_existing(fonts[i].from);
        if (src) w64_log("[fonts] %s from %s: %s", p, src, write_renamed(src, fonts[i].face, p, fonts[i].names) ? "failed" : "ok");
        else w64_log("[fonts] no system font for %s", fonts[i].file);
    }
}
