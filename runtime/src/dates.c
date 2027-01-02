/*
 * dates.c - the dates of saves brought from a PC ("2/16/2024 6:14:44 p. m.").
 *
 * The game keeps the date of a save as text, in the format of the region it was saved in, and reads it back with
 * DateTime.Parse in the region it runs in. The runtime says en-US (k32_misc.c, win_extra.c), and en-US does not
 * know "a. m." and "p. m.", so the list of saves shows the current time instead.
 *
 * The region stays en-US. The game finds its newest save (SaveSlotManager.GetLatestSaveSlotData: "Game Over", the
 * cursor of the list) by turning the newest date back into text and looking for the save with exactly that text,
 * so in a region that writes "p. m." no save made so far in the app is found. Only the reader learns something:
 * the table of words of the en-US DateTimeFormatInfo gets "a. m." and "p. m." as other names of AM and PM.
 * Nothing that the game writes changes, neither dates nor numbers.
 *
 * The other PCs wrote the day first ("25/12/2024 07:38:23 a. m."), which en-US cannot read any way; and a date
 * with both numbers of 12 or less ("06/12/2024 ...") is read with the day and month the other way round when the
 * PC wrote the day first. The date text of each save already loaded in memory (SaveSlotData.timeStamp) is changed
 * for the text the game writes itself in en-US, the same text DateTime.ToString gives for that date; the save
 * files are not touched. Whether a doubtful date ("4/9" or "9/4") is day-first is decided by the date of its own
 * file (slotN.sav, named as the base64 of its SHA-256), then by the other saves of the same folder, and if it
 * cannot be known, it takes the date of its file.
 * The words "a. m." and "p. m." are taught to en-US except on Spanish regions that write the day first (Mexico, Argentina
 * and others); even on those devices, the save dates already loaded in memory are still normalized to AM/PM.
 */
#include "managed.h"
#include <time.h>
#include <sys/stat.h>

/*
 * 1: the words are taught. `lang` is the language of the device (W64_LANG: "es-MX", "es-Latn-US", "en-US"; NULL or
 * empty: not known). 0 for the Spanish regions that write the day first and "a. m.", "p. m.": those words are not
 * added to en-US there, although save slots in memory are still normalized to AM/PM.
 */
int w64_dates_teach(const char *lang)
{
    static const char *const day_first[] = { "419", "AR", "BO", "CO", "CR", "DO", "GT", "HN", "MX", "NI", "PE", "PY", "SV", "VE" };
    if (!lang || strncmp(lang, "es", 2) || (lang[2] != '-' && lang[2] != '_')) return 1;
    for (const char *p = lang + 3; *p; ) {
        size_t n = strcspn(p, "-_");
        if (n == 2 || n == 3) {                  /* the region; a script has four letters */
            for (size_t i = 0; i < sizeof day_first / sizeof *day_first; i++)
                if (strlen(day_first[i]) == n && !strncmp(p, day_first[i], n)) return 0;
            return 1;
        }
        p += n;
        if (*p) p++;
    }
    return 1;
}

static uint32_t offset_of(CPU *c, uint64_t klass, const char *name)
{
    API(class_get_field_from_name); API(field_get_offset);
    uint64_t f = klass ? w64_call(c, f_class_get_field_from_name, 2, klass, PTR(name)) : 0;
    return f ? (uint32_t)w64_call(c, f_field_get_offset, 1, f) : 0;
}

static int is_text(CPU *c, uint64_t s, const char *ascii)
{
    API(string_chars); API(string_length);
    size_t n = strlen(ascii);
    if (!s || (uint32_t)w64_call(c, f_string_length, 1, s) != n) return 0;
    const uint16_t *w = (const uint16_t *)(uintptr_t)w64_call(c, f_string_chars, 1, s);
    for (size_t i = 0; i < n; i++) if (w[i] != (unsigned char)ascii[i]) return 0;
    return 1;
}

/* 0: taught, and a date with the new words is read. Otherwise the step that did not answer. */
static int teach(CPU *c)
{
    static const struct { const char *known, *also; } word[2] = { { "AM", "a. m." }, { "PM", "p. m." } };
    API(array_length); API(string_new);
    uint64_t k = class_of(c, "mscorlib", "System.Globalization", "DateTimeFormatInfo");
    uint64_t info = invoke(c, method_of(c, k, "get_CurrentInfo", 0), 0, NULL, NULL);
    if (!info) return 1;
    /* (makes the table if nothing has been read yet, or gives the one there is) */
    uint64_t table = invoke(c, method_of(c, k, "CreateTokenHashTable", 0), info, NULL, NULL);
    if (!table) return 2;

    /* The kind and the value of each new word are those of the word it stands for. */
    int32_t kind[2], value[2], found = 0;
    uint32_t len = (uint32_t)w64_call(c, f_array_length, 1, table);
    for (uint32_t i = 0; i < len && found != 3; i++) {
        uint64_t e = rd64(table + 32 + 8 * (uint64_t)i);     /* (the items of an array start at 32) */
        if (!e) continue;
        uint64_t ke = class_of_object(c, e);
        uint32_t at_text = offset_of(c, ke, "tokenString"), at_kind = offset_of(c, ke, "tokenType"), at_value = offset_of(c, ke, "tokenValue");
        if (!at_text || !at_kind || !at_value) return 3;
        for (int w = 0; w < 2; w++)
            if (is_text(c, rd64(e + at_text), word[w].known)) {
                kind[w] = (int32_t)rd32(e + at_kind); value[w] = (int32_t)rd32(e + at_value); found |= 1 << w;
            }
    }
    if (found != 3) return 3;

    uint64_t insert = method_of(c, k, "InsertHash", 4);
    for (int w = 0; w < 2; w++) {
        void *args[4] = { (void *)(uintptr_t)table, (void *)(uintptr_t)w64_call(c, f_string_new, 1, PTR(word[w].also)), &kind[w], &value[w] };
        int failed;
        invoke(c, insert, info, args, &failed);
        if (failed) return 4;
    }

    uint64_t dt = class_of(c, "mscorlib", "System", "DateTime"), read = 0;
    void *args[2] = { (void *)(uintptr_t)w64_call(c, f_string_new, 1, PTR("1/2/2000 3:04:05 p. m.")), &read };
    uint64_t ok = invoke(c, method_of(c, dt, "TryParse", 2), 0, args, NULL);
    return ok && (rd32(ok + 16) & 0xFF) ? 0 : 5;             /* (a boxed bool) */
}

/* ---------------------------------------------------------------- the date text of a save */

typedef struct { const char *text; long long time; } w64_date_entry;   /* time: its file's date, 0 if not known */

enum { ORDER_NONE = 0, ORDER_MONTH = 1, ORDER_DAY = 2 };               /* a/b: month/day or day/month */

static int leap(int y) { return (y % 4 == 0 && y % 100 != 0) || y % 400 == 0; }
static int month_days(int y, int m)
{
    static const signed char d[] = { 31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31 };
    return m < 1 || m > 12 ? 0 : m == 2 && leap(y) ? 29 : d[m - 1];
}
static int valid_date(int y, int m, int d) { return m >= 1 && m <= 12 && d >= 1 && d <= month_days(y, m); }

/* Days from 1970-01-01 (Howard Hinnant's civil calendar). */
static long long days_from_civil(int y, int m, int d)
{
    long long yy = y - (m <= 2);
    long long era = (yy >= 0 ? yy : yy - 399) / 400;
    long long yoe = yy - era * 400;
    long long doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
    long long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    return era * 146097 + doe - 719468;
}
/* The date and hour as if it were UTC: only used to compare with the file's date, with 36 hours to spare. */
static long long pseudo_epoch(int y, int m, int d, int h, int mi, int s)
{
    return days_from_civil(y, m, d) * 86400LL + h * 3600 + mi * 60 + s;
}

static int read_number(const char **p, int max_digits, int *out)
{
    int n = 0, v = 0;
    while (n < max_digits && **p >= '0' && **p <= '9') { v = v * 10 + (**p - '0'); (*p)++; n++; }
    if (!n) return 0;
    *out = v;
    return n;
}

/* a/b/yyyy h:mm:ss a. m. | p. m. | AM | PM (as a PC or the app writes).
 * *padded: 1 if any of a, b, h has a leading '0' (dd/MM/yyyy hh:mm:ss),
 *          0 if any of a, b, h is a single digit (M/d/yyyy h:mm:ss),
 *         -1 if all three are two digits >= 10 (cannot tell). */
static int parse_date_text(const char *s, int *a, int *b, int *y, int *h, int *mi, int *se, int *pm, int *is_ampm, int *padded)
{
    if (!s) return 0;
    const char *p = s;
    const char *pa = p;
    int na = read_number(&p, 2, a);
    if (!na || *p++ != '/') return 0;
    const char *pb = p;
    int nb = read_number(&p, 2, b);
    if (!nb || *p++ != '/') return 0;
    if (read_number(&p, 4, y) != 4 || *p++ != ' ') return 0;
    const char *ph = p;
    int nh = read_number(&p, 2, h);
    if (!nh || *p++ != ':') return 0;
    if (read_number(&p, 2, mi) != 2 || *p++ != ':') return 0;
    if (read_number(&p, 2, se) != 2 || *p++ != ' ') return 0;
    if (!strcmp(p, "AM")) { *pm = 0; if (is_ampm) *is_ampm = 1; }
    else if (!strcmp(p, "PM")) { *pm = 1; if (is_ampm) *is_ampm = 1; }
    else if (!strcmp(p, "a. m.")) { *pm = 0; if (is_ampm) *is_ampm = 0; }
    else if (!strcmp(p, "p. m.")) { *pm = 1; if (is_ampm) *is_ampm = 0; }
    else return 0;
    if (*h < 1 || *h > 12 || *mi > 59 || *se > 59) return 0;       /* (a PC never writes 24 h here) */
    if (padded) {
        if ((na == 2 && *pa == '0') || (nb == 2 && *pb == '0') || (nh == 2 && *ph == '0')) *padded = 1;
        else if (na == 1 || nb == 1 || nh == 1) *padded = 0;
        else *padded = -1;
    }
    return 1;
}

static int hour24(int h, int pm) { return pm ? (h == 12 ? 12 : h + 12) : (h == 12 ? 0 : h); }

static int build_canonical(int y, int m, int d, int h, int mi, int s, char *out, size_t cap)
{
    if (!valid_date(y, m, d) || h < 0 || h > 23 || mi < 0 || mi > 59 || s < 0 || s > 59) return 0;
    int h12 = h % 12; if (!h12) h12 = 12;
    int n = snprintf(out, cap, "%d/%d/%04d %d:%02d:%02d %s", m, d, y, h12, mi, s, h < 12 ? "AM" : "PM");
    return n > 0 && (size_t)n < cap;
}

static int matches_time(long long when, long long file_time)
{
    long long d = when - file_time;
    if (d < 0) d = -d;
    return d <= 36 * 3600LL;                              /* (the file may be copied with its date as it was) */
}

/* The order of a/b when it is not doubtful (one of them is over 12), or ORDER_NONE. */
static int clear_order(int a, int b, int y, int *m, int *d)
{
    if (valid_date(y, b, a) && a > 12) { *m = b; *d = a; return ORDER_DAY; }
    if (valid_date(y, a, b) && b > 12) { *m = a; *d = b; return ORDER_MONTH; }
    return ORDER_NONE;
}

/* Decides the order for a date, with its file date (hour already in 24-hour form) and the other saves.
 * *weak is set to 1 when the order was not certain (ORDER_NONE or cross-style fallback only). */
static int choose_order(int a, int b, int y, int h24, int mi, int se, int style, long long file_time,
                        const w64_date_entry *folder, int n, int *weak)
{
    if (weak) *weak = 0;
    int m = 0, d = 0;
    int clear = clear_order(a, b, y, &m, &d);
    if (clear) return clear;

    int ok_month = valid_date(y, a, b), ok_day = valid_date(y, b, a);
    if (!ok_month && !ok_day) return ORDER_NONE;
    if (!ok_day) return ORDER_MONTH;
    if (!ok_month) return ORDER_DAY;

    if (file_time > 0) {
        int mm = matches_time(pseudo_epoch(y, a, b, h24, mi, se), file_time);
        int md = matches_time(pseudo_epoch(y, b, a, h24, mi, se), file_time);
        if (mm && !md) return ORDER_MONTH;
        if (md && !mm) return ORDER_DAY;
        if (mm && md) return ORDER_MONTH;                    /* (a == b, or the same day in the end) */
    }

    int same_month = 0, same_day = 0;
    int votes_month = 0, votes_day = 0;
    for (int i = 0; folder && i < n; i++) {
        if (!folder[i].text) continue;
        int sa, sb, sy, sh, smi, sse, spm, sampm, sstyle;
        if (!parse_date_text(folder[i].text, &sa, &sb, &sy, &sh, &smi, &sse, &spm, &sampm, &sstyle)) continue;
        if (sampm) continue;                                 /* (AM/PM says nothing about a PC writing a. m./p. m.) */
        int sh24 = hour24(sh, spm), sm, sd;
        int so = clear_order(sa, sb, sy, &sm, &sd);
        if (!so && folder[i].time > 0 && valid_date(sy, sa, sb) && valid_date(sy, sb, sa)) {
            int smm = matches_time(pseudo_epoch(sy, sa, sb, sh24, smi, sse), folder[i].time);
            int smd = matches_time(pseudo_epoch(sy, sb, sa, sh24, smi, sse), folder[i].time);
            if (smm && !smd) so = ORDER_MONTH;
            else if (smd && !smm) so = ORDER_DAY;
        }
        if (so == ORDER_MONTH) {
            votes_month++;
            if (style >= 0 && sstyle == style) same_month++;
        } else if (so == ORDER_DAY) {
            votes_day++;
            if (style >= 0 && sstyle == style) same_day++;
        }
    }
    if (style >= 0 && same_month != same_day) return same_month > same_day ? ORDER_MONTH : ORDER_DAY;
    if (votes_month > votes_day) { if (weak && style >= 0) *weak = 1; return ORDER_MONTH; }
    if (votes_day > votes_month) { if (weak && style >= 0) *weak = 1; return ORDER_DAY; }
    if (weak) *weak = 1;
    return ORDER_NONE;
}

static int from_file_date(long long file_time, char *out, size_t cap)
{
    if (file_time <= 0) return 0;
    time_t t = (time_t)file_time;
    struct tm *p = localtime(&t), tm;
    if (!p) return 0;
    tm = *p;
    return build_canonical(tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday, tm.tm_hour, tm.tm_min, tm.tm_sec, out, cap);
}

static int w64_dates_fix_ex(const char *text, long long file_time, const w64_date_entry *folder, int n,
                            char *out, size_t cap, int *weak)
{
    if (weak) *weak = 0;
    int a, b, y, h, mi, se, pm, is_ampm, style;
    if (!parse_date_text(text, &a, &b, &y, &h, &mi, &se, &pm, &is_ampm, &style)) return 0;
    int h24 = hour24(h, pm);
    if (is_ampm) {
        /* AM/PM is what the game itself (and an English PC) writes, month first: only fix if a > 12. */
        if (a > 12 && valid_date(y, b, a)) return build_canonical(y, b, a, h24, mi, se, out, cap);
        return 0;
    }
    if (a == b) {
        /* Same number either way: never guess or replace with the file's date. */
        return valid_date(y, a, b) && build_canonical(y, a, b, h24, mi, se, out, cap);
    }
    int order = choose_order(a, b, y, h24, mi, se, style, file_time, folder, n, weak);
    int m, d;
    if (order == ORDER_MONTH) { m = a; d = b; }
    else if (order == ORDER_DAY) { m = b; d = a; }
    else {
        /* Cannot be known: the date of its file, if there is one. */
        if (from_file_date(file_time, out, cap)) return 1;
        return 0;
    }
    if (!build_canonical(y, m, d, h24, mi, se, out, cap)) return 0;
    return 1;
}

/*
 * One save: `text` is the date it keeps, `file_time` the date of its file (seconds since 1970, 0 if unknown) and
 * `folder` the other saves of the same folder (their text and file date). 1: `out` is the text the game reads in
 * en-US (the same DateTime.ToString writes); 0: the text is not recognized and is left as it is.
 */
int w64_dates_fix(const char *text, long long file_time, const w64_date_entry *folder, int n, char *out, size_t cap)
{
    return w64_dates_fix_ex(text, file_time, folder, n, out, cap, NULL);
}

/* ---------------------------------------------------------------- the date of the save file */

static void sha256_block(uint32_t h[8], const unsigned char blk[64])
{
    static const uint32_t k[64] = {
        0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,
        0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,
        0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,
        0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,
        0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,
        0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,
        0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,
        0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2 };
    uint32_t w[64];
    for (int i = 0; i < 16; i++)
        w[i] = (uint32_t)blk[i*4] << 24 | (uint32_t)blk[i*4+1] << 16 | (uint32_t)blk[i*4+2] << 8 | blk[i*4+3];
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = ((w[i-15] >> 7) | (w[i-15] << 25)) ^ ((w[i-15] >> 18) | (w[i-15] << 14)) ^ (w[i-15] >> 3);
        uint32_t s1 = ((w[i-2] >> 17) | (w[i-2] << 15)) ^ ((w[i-2] >> 19) | (w[i-2] << 13)) ^ (w[i-2] >> 10);
        w[i] = w[i-16] + s0 + w[i-7] + s1;
    }
    uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t S1 = ((e >> 6) | (e << 26)) ^ ((e >> 11) | (e << 21)) ^ ((e >> 25) | (e << 7));
        uint32_t ch = (e & f) ^ (~e & g), t1 = hh + S1 + ch + k[i] + w[i];
        uint32_t S0 = ((a >> 2) | (a << 30)) ^ ((a >> 13) | (a << 19)) ^ ((a >> 22) | (a << 10));
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c), t2 = S0 + maj;
        hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
    }
    h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
}

static void sha256(const unsigned char *msg, size_t len, unsigned char out[32])
{
    uint32_t h[8] = { 0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19 };
    unsigned char blk[64];
    size_t i = 0;
    while (len - i >= 64) { sha256_block(h, msg + i); i += 64; }
    size_t rem = len - i;
    memset(blk, 0, sizeof blk);
    memcpy(blk, msg + i, rem);
    blk[rem] = 0x80;
    if (rem >= 56) { sha256_block(h, blk); memset(blk, 0, sizeof blk); }
    uint64_t bits = (uint64_t)len * 8;
    for (int j = 0; j < 8; j++) blk[56 + j] = (unsigned char)(bits >> (56 - 8 * j));
    sha256_block(h, blk);
    for (int j = 0; j < 8; j++) {
        out[j*4] = (unsigned char)(h[j] >> 24); out[j*4+1] = (unsigned char)(h[j] >> 16);
        out[j*4+2] = (unsigned char)(h[j] >> 8); out[j*4+3] = (unsigned char)h[j];
    }
}

static void b64_sha256(const unsigned char in[32], char out[45])
{
    static const char tbl[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    int o = 0;
    for (int i = 0; i < 32; ) {
        unsigned a = (unsigned)in[i++] << 16;
        int rem = 1;
        if (i < 32) { a |= (unsigned)in[i++] << 8; rem++; }
        if (i < 32) { a |= (unsigned)in[i++]; rem++; }
        out[o++] = tbl[(a >> 18) & 63];
        out[o++] = tbl[(a >> 12) & 63];
        out[o++] = rem >= 2 ? tbl[(a >> 6) & 63] : '=';
        out[o++] = rem >= 3 ? tbl[a & 63] : '=';
    }
    out[o] = 0;
    for (int i = 0; i < o; i++) if (out[i] == '/') out[i] = '=';   /* (the game's file name has no '/') */
}

/* The date of this slot's file (slotN.sav, named as the base64 of its SHA-256); 0 if it is not there. */
static long long save_file_time(const char *save_dir, int id)
{
    char plain[32], hashed[48], win[1200], host[1200];
    unsigned char digest[32];
    snprintf(plain, sizeof plain, "slot%d.sav", id);
    sha256((const unsigned char *)plain, strlen(plain), digest);
    b64_sha256(digest, hashed);
    for (int k = 0; k < 2; k++) {
        const char *name = k ? plain : hashed;
        size_t dl = strlen(save_dir);
        int sep = dl && save_dir[dl - 1] != '/' && save_dir[dl - 1] != '\\';
        snprintf(win, sizeof win, "%s%s%s", save_dir, sep ? "/" : "", name);
        w64_host_path(win, host, sizeof host);
        struct stat st;
        if (stat(host, &st) == 0) return (long long)st.st_mtime;
    }
    return 0;
}

/* ---------------------------------------------------------------- the saves already loaded */

#define MAX_SLOTS 64
static int copy_string(CPU *c, uint64_t s, char *buf, size_t cap)
{
    API(string_chars); API(string_length);
    if (!s) { buf[0] = 0; return 0; }
    uint32_t n = (uint32_t)w64_call(c, f_string_length, 1, s);
    if (n >= cap) n = (uint32_t)cap - 1;
    const uint16_t *w = (const uint16_t *)(uintptr_t)w64_call(c, f_string_chars, 1, s);
    for (uint32_t i = 0; i < n; i++) buf[i] = w[i] < 128 ? (char)w[i] : '?';
    buf[n] = 0;
    return (int)n;
}

static int collect_list(CPU *c, uint64_t list, uint64_t *objs, int n)
{
    if (!list) return n;
    static uint32_t off_items, off_size;
    if (!off_items || !off_size) {
        uint64_t lk = class_of_object(c, list);
        off_items = offset_of(c, lk, "_items");
        off_size = offset_of(c, lk, "_size");
    }
    if (!off_items || !off_size) return n;
    uint64_t items = rd64(list + off_items);
    int size = (int)rd32(list + off_size);
    if (!items) return n;
    for (int i = 0; i < size && n < MAX_SLOTS; i++) {
        uint64_t o = rd64(items + 32 + 8 * (uint64_t)i);
        if (o) objs[n++] = o;
    }
    return n;
}

typedef struct {
    uint64_t obj, ts;
    int id, dirty, weak, cache;
    char text[64], orig[64], result[64];
    long long time;
} date_slot;

static void check_slots(CPU *c, const date_slot *slot, int ns, int off_ts,
                        const char (*seen_text)[64], int nseen)
{
    int ok = 0, bad = 0;
    char changed[256];
    size_t pos = 0;
    changed[0] = 0;
    for (int i = 0; i < ns; i++) {
        int ci = slot[i].cache;
        if (ci < 0 || ci >= nseen) continue;
        char cur[64];
        copy_string(c, rd64(slot[i].obj + off_ts), cur, sizeof cur);
        if (!strcmp(cur, seen_text[ci])) ok++;
        else {
            bad++;
            if (pos < sizeof changed)
                pos += (size_t)snprintf(changed + pos, sizeof changed - pos, " %d", slot[i].id);
        }
    }
    if (bad) w64_log("[dates] check: %d ok, %d changed:%s", ok, bad, changed);
    else w64_log("[dates] check: %d ok, 0 changed", ok);
}

/* Every frame (while something changed, once): the save dates in memory are put in the form en-US reads. */
static int dates_slots(CPU *c)
{
    static uint64_t mgr, sm;
    static char save_dir[1024];
    static int have_dir, off_ts, off_id, busy, slots_ready, no_barrier_logged;
    static uint32_t off_list, off_auto, off_susp;
    static uint64_t seen_obj[MAX_SLOTS], seen_ts[MAX_SLOTS];
    static long long seen_time[MAX_SLOTS];
    static char seen_text[MAX_SLOTS][64], seen_orig[MAX_SLOTS][64];
    static unsigned char seen_weak[MAX_SLOTS];
    static int nseen;
    static int check_stage, check_frames;
    static time_t check_at;
    if (busy) return 1;
    busy = 1;
    if (!sm) sm = class_of(c, "Assembly-CSharp", "Last.Management", "SaveSlotManager");
    if (!sm) { busy = 0; return 0; }
    if (!mgr) {
        uint64_t mi = method_of(c, sm, "Instance", 0);
        if (!mi) { busy = 0; return 0; }
        int failed = 0;
        mgr = invoke(c, mi, 0, NULL, &failed);
        if (failed) mgr = 0;
        if (!mgr) { busy = 0; return 0; }
    }
    if (!have_dir) {
        uint64_t mp = method_of(c, sm, "GetSavePath", 0);
        if (!mp) { busy = 0; return 0; }
        uint64_t path = invoke(c, mp, mgr, NULL, NULL);
        if (!path) { busy = 0; return 0; }
        copy_string(c, path, save_dir, sizeof save_dir);
        have_dir = 1;
    }
    if (!off_ts || !off_id) {
        uint64_t sd = class_of(c, "Assembly-CSharp", "Last.Management", "SaveSlotData");
        off_ts = (int)offset_of(c, sd, "timeStamp");
        off_id = (int)offset_of(c, sd, "id");
        if (!off_ts || !off_id) { busy = 0; return 0; }
    }
    if (!slots_ready) {
        off_list = offset_of(c, sm, "<SaveSlotDataList>k__BackingField");
        off_auto = offset_of(c, sm, "<AutoSlot>k__BackingField");
        off_susp = offset_of(c, sm, "<SuspendedSlot>k__BackingField");
        slots_ready = 1;
    }
    uint64_t all[MAX_SLOTS];
    int n = 0;
    uint64_t list = off_list ? rd64(mgr + off_list)
                             : invoke(c, method_of(c, sm, "get_SaveSlotDataList", 0), mgr, NULL, NULL);
    n = collect_list(c, list, all, n);
    uint64_t auto_s = off_auto ? rd64(mgr + off_auto) : 0;
    uint64_t susp_s = off_susp ? rd64(mgr + off_susp) : 0;
    if (!off_auto) { uint64_t m = method_of(c, sm, "get_AutoSlot", 0); if (m) auto_s = invoke(c, m, mgr, NULL, NULL); }
    if (!off_susp) { uint64_t m = method_of(c, sm, "get_SuspendedSlot", 0); if (m) susp_s = invoke(c, m, mgr, NULL, NULL); }
    for (int k = 0; k < 2 && n < MAX_SLOTS; k++) {
        uint64_t o = k ? susp_s : auto_s;
        if (!o) continue;
        int dup = 0;
        for (int i = 0; i < n; i++) if (all[i] == o) dup = 1;
        if (!dup) all[n++] = o;
    }
    if (!n) { busy = 0; return 1; }

    date_slot slot[MAX_SLOTS];
    w64_date_entry folder[MAX_SLOTS];
    int ns = 0, work = 0;
    for (int i = 0; i < n; i++) {
        uint64_t ts = rd64(all[i] + off_ts);
        if (!ts) continue;
        int ci = -1;
        for (int j = 0; j < nseen; j++) if (seen_obj[j] == all[i]) { ci = j; break; }
        slot[ns].obj = all[i];
        slot[ns].ts = ts;
        slot[ns].id = (int)rd32(all[i] + off_id);
        slot[ns].cache = ci;
        if (ci >= 0 && seen_ts[ci] == ts) {
            snprintf(slot[ns].text, sizeof slot[ns].text, "%s", seen_text[ci]);
            snprintf(slot[ns].orig, sizeof slot[ns].orig, "%s", seen_orig[ci]);
            slot[ns].time = seen_time[ci];
            slot[ns].dirty = 0;
            slot[ns].weak = seen_weak[ci];
        } else {
            copy_string(c, ts, slot[ns].text, sizeof slot[ns].text);
            memcpy(slot[ns].orig, slot[ns].text, sizeof slot[ns].orig);
            slot[ns].time = slot[ns].id > 0 && have_dir ? save_file_time(save_dir, slot[ns].id) : 0;
            slot[ns].dirty = 1;
            slot[ns].weak = 0;
            work++;
        }
        ns++;
    }
    if (!ns) { busy = 0; return 1; }
    for (int i = 0; i < ns; i++) { folder[i].text = slot[i].orig; folder[i].time = slot[i].time; }
    int change[MAX_SLOTS], count = 0;
    uint64_t new_ts[MAX_SLOTS];
    for (int i = 0; i < ns; i++) {
        change[i] = 0;
        new_ts[i] = slot[i].ts;
        snprintf(slot[i].result, sizeof slot[i].result, "%s", slot[i].text);
        if (work && (slot[i].dirty || slot[i].weak)) {
            int weak = 0;
            char cand[64];
            if (w64_dates_fix_ex(slot[i].orig, slot[i].time, folder, ns, cand, sizeof cand, &weak)) {
                snprintf(slot[i].result, sizeof slot[i].result, "%s", cand);
                if (strcmp(slot[i].result, slot[i].text)) { change[i] = 1; count++; }
            }
            slot[i].weak = weak;
        }
        if (slot[i].dirty || change[i]) {
            w64_log("[dates] slot %d: \"%s\" -> \"%s\" (%s, len=%zu, mtime=%lld, weak=%d)",
                    slot[i].id, slot[i].text, slot[i].result,
                    change[i] ? "fixed" : "kept", strlen(slot[i].result),
                    slot[i].time, slot[i].weak);
        }
    }
    if (count) {
        API(string_new); API(gc_disable); API(gc_enable); API(gc_wbarrier_set_field);
        if (!f_gc_wbarrier_set_field) {
            if (!no_barrier_logged) {
                w64_log("[dates] il2cpp_gc_wbarrier_set_field not available; save dates not modified");
                no_barrier_logged = 1;
            }
            for (int i = 0; i < ns; i++) if (change[i]) {
                change[i] = 0;
                snprintf(slot[i].result, sizeof slot[i].result, "%s", slot[i].text);
            }
            count = 0;
        } else {
            w64_call(c, f_gc_disable, 0);
            for (int i = 0; i < ns; i++) if (change[i]) {
                uint64_t s = w64_call(c, f_string_new, 1, PTR(slot[i].result));
                if (s) {
                    new_ts[i] = s;
                    w64_call(c, f_gc_wbarrier_set_field, 3, slot[i].obj, slot[i].obj + (uint64_t)off_ts, s);
                } else {
                    count--;
                    snprintf(slot[i].result, sizeof slot[i].result, "%s", slot[i].text);
                }
            }
            w64_call(c, f_gc_enable, 0);
            if (count) {
                w64_log("[dates] save dates fixed: %d", count);
                check_stage = 1;
                check_frames = 0;
                check_at = 0;
            }
        }
    }
    if (check_stage == 1 && ++check_frames >= 300) {
        check_slots(c, slot, ns, off_ts, seen_text, nseen);
        check_stage = 2;
        check_at = time(NULL) + 30;
    } else if (check_stage == 2 && time(NULL) >= check_at) {
        check_slots(c, slot, ns, off_ts, seen_text, nseen);
        check_stage = 3;
    }
    if (work) {
        for (int i = 0; i < ns; i++) {
            seen_obj[i] = slot[i].obj;
            seen_ts[i] = new_ts[i];
            seen_time[i] = slot[i].time;
            snprintf(seen_text[i], sizeof seen_text[i], "%s", slot[i].result);
            snprintf(seen_orig[i], sizeof seen_orig[i], "%s", slot[i].orig);
            seen_weak[i] = (unsigned char)slot[i].weak;
        }
        nseen = ns;
    }
    busy = 0;
    return 1;
}

/* Called each time the main thread looks for messages, once per frame. It teaches once, before any list of saves. */
void w64_dates_poll(CPU *c)
{
    static uint64_t main_thread; static int warm, done, inside; static int retry, ok;
    if (inside) return;
    if (!main_thread) main_thread = w64_thread_id();
    if (w64_thread_id() != main_thread) return;
    if (!done) {
        if (warm < 300) { warm += api("il2cpp_domain_get") != 0; return; }          /* the engine has started by then */
        done = 1;
        if (!w64_dates_teach(getenv("W64_LANG"))) {
            /* Day-first Spanish devices do not teach "a. m."/"p. m.", but still normalize slots to AM/PM. */
            ok = 1;
        } else {
            API(gc_disable); API(gc_enable);
            inside = 1;
            w64_call(c, f_gc_disable, 0);                             /* the new strings are only held from here */
            int step = teach(c);
            w64_call(c, f_gc_enable, 0);
            inside = 0;
            if (step) { w64_log("[dates] \"a. m.\" and \"p. m.\" not taught (step %d)", step); return; }
            w64_log("[dates] dates with \"a. m.\" and \"p. m.\" are read");
            ok = 1;
        }
    }
    if (ok) {
        if (retry > 0) { retry--; return; }
        if (!dates_slots(c)) retry = 600;
    }
}
