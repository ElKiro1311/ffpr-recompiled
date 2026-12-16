/*
 * modules_lazy.c - module table for Lazy JIT builds, found at run time (no generated game code).
 *
 * The APK is the same for every game: the executable is the *.exe that has a <name>_Data folder next
 * to it, followed by UnityPlayer.dll, GameAssembly.dll, baselib.dll when present, and every plug-in
 * DLL of the game. Imports and code are read from the player's own files on the device.
 *
 * Plug-ins with a host replacement (steam_api64.dll -> steam.c) are left out.
 */
#ifdef W64_LAZY_JIT
#define _GNU_SOURCE
#include "w64.h"
#include <dirent.h>
#include <fcntl.h>
#include <strings.h>
#include <sys/stat.h>
#include <unistd.h>

static const uint32_t k_zero_disp = 0;
w64_modspec_t w64_modspecs[W64_MAX_MODULES];
int w64_nmodspecs;

static const char *const k_hosted[] = { "steam_api64.dll", NULL };

static int ends_with(const char *s, const char *suffix)
{
    size_t a = strlen(s), b = strlen(suffix);
    return a >= b && !strcasecmp(s + a - b, suffix);
}

/* SizeOfImage from the PE header, 0 if the file is missing or not a PE32+ image */
static uint32_t image_size(const char *path)
{
    uint8_t h[0x1000];
    int fd = open(path, O_RDONLY);
    if (fd < 0) return 0;
    ssize_t n = read(fd, h, sizeof h);
    close(fd);
    if (n < 0x200 || h[0] != 'M' || h[1] != 'Z') return 0;
    uint32_t pe; memcpy(&pe, h + 0x3c, 4);
    if ((ssize_t)pe + 0x60 + 24 > n || memcmp(h + pe, "PE\0\0", 4)) return 0;
    uint16_t magic; memcpy(&magic, h + pe + 24, 2);
    if (magic != 0x20b) return 0;
    uint32_t sz; memcpy(&sz, h + pe + 24 + 56, 4);
    return sz;
}

/* Adds one module at `*next` and moves *next past it (16 MB steps, so bases do not depend on small
 * size differences between games). Returns 1 if the file exists. */
static int add(const char *gamedir, const char *rel, uint64_t *next)
{
    char path[1400];
    snprintf(path, sizeof path, "%s/%s", gamedir, rel);
    uint32_t sz = image_size(path);
    if (!sz) return 0;
    if (w64_nmodspecs >= W64_MAX_MODULES) { w64_log("[mod] too many modules, %s left out", rel); return 0; }
    const char *leaf = strrchr(rel, '/');
    leaf = leaf ? leaf + 1 : rel;
    char *name = strdup(leaf), *dot = strrchr(name, '.');
    if (dot) *dot = 0;
    w64_modspec_t *m = &w64_modspecs[w64_nmodspecs++];
    m->name = name; m->file = strdup(rel); m->base = *next;
    m->disp = NULL; m->ndisp = &k_zero_disp; m->imps = NULL; m->nimps = 0;
    *next = (*next + sz + 0xFFFFFFull) & ~0xFFFFFFull;
    return 1;
}

static int by_name(const void *a, const void *b) { return strcasecmp(*(char *const *)a, *(char *const *)b); }

int w64_discover_modules(const char *gamedir)
{
    char stem[256] = "", path[1400];
    DIR *d = opendir(gamedir);
    if (!d) { w64_log("[mod] cannot read %s", gamedir); return -1; }
    for (struct dirent *e; (e = readdir(d)); ) {
        if (!ends_with(e->d_name, ".exe")) continue;
        char s[256]; snprintf(s, sizeof s, "%.*s", (int)(strlen(e->d_name) - 4), e->d_name);
        struct stat st;
        snprintf(path, sizeof path, "%s/%s_Data", gamedir, s);
        if (stat(path, &st) || !S_ISDIR(st.st_mode)) continue;
        snprintf(stem, sizeof stem, "%s", s);
        break;
    }
    closedir(d);
    if (!stem[0]) { w64_log("[mod] no <name>.exe with a <name>_Data folder in %s", gamedir); return -1; }

    w64_nmodspecs = 0;
    uint64_t next = 0x140000000ull;
    char rel[700];
    snprintf(rel, sizeof rel, "%s.exe", stem);
    if (!add(gamedir, rel, &next)) return -1;
    next = 0x180000000ull;
    add(gamedir, "UnityPlayer.dll", &next);
    add(gamedir, "GameAssembly.dll", &next);
    add(gamedir, "baselib.dll", &next);

    static const char *const dirs[] = { "Plugins/x86_64", "Plugins", NULL };
    for (int k = 0; dirs[k]; k++) {
        char *list[64]; int n = 0;
        snprintf(path, sizeof path, "%s/%s_Data/%s", gamedir, stem, dirs[k]);
        if (!(d = opendir(path))) continue;
        for (struct dirent *e; (e = readdir(d)) && n < 64; ) {
            if (!ends_with(e->d_name, ".dll")) continue;
            int hosted = 0;
            for (int i = 0; k_hosted[i]; i++) hosted |= !strcasecmp(e->d_name, k_hosted[i]);
            if (!hosted) list[n++] = strdup(e->d_name);
        }
        closedir(d);
        qsort(list, (size_t)n, sizeof *list, by_name);      /* readdir order is not stable */
        for (int i = 0; i < n; i++) {
            snprintf(rel, sizeof rel, "%s_Data/%s/%s", stem, dirs[k], list[i]);
            add(gamedir, rel, &next);
            free(list[i]);
        }
    }
    return 0;
}
#endif /* W64_LAZY_JIT */
