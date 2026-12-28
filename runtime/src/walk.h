/*
 * walk.h - bytes of a module changed in memory when the game is opened, if the player chose it.
 *
 * W64_WALK: unset or empty = nothing; "60", "80" or "120" = the option chosen; anything else = nothing, and a
 * line in the log. Each module in the table is named by its PE TimeDateStamp and SizeOfImage. Each site gives
 * its RVA inside the module, the bytes it has now, and the bytes it must have for "60", "80" and "120"; a
 * site that does not change for an option holds the bytes it has now there.
 *
 * All or nothing: if the module is not the one in the table, or one site does not hold the bytes it has now,
 * no byte is changed. The expected bytes are compared when the module is already relocated (modules.c), so a
 * site that a relocation moved will not match the table and the whole change is refused.
 *
 * One line in the log for the whole startup: w64_walk_apply is called for each module as it is mapped, and
 * w64_walk_done after the last one; only the change made or the reason nothing could be done is logged.
 */
#pragma once
#include <stddef.h>
#include <stdint.h>

#define W64_WALK_SITE_MAX 64

typedef struct {
    uint32_t rva;                        /* address inside the module */
    uint8_t len;                         /* bytes of now, opt60, opt80 and opt120 used */
    uint8_t now[W64_WALK_SITE_MAX];
    uint8_t opt60[W64_WALK_SITE_MAX];
    uint8_t opt80[W64_WALK_SITE_MAX];
    uint8_t opt120[W64_WALK_SITE_MAX];
} w64_walk_site_t;

typedef struct {
    const char *name;
    uint32_t time_date_stamp;            /* PE TimeDateStamp */
    uint32_t size_of_image;              /* PE SizeOfImage */
    const w64_walk_site_t *sites;
    int n_sites;
} w64_walk_module_t;

typedef struct {
    const w64_walk_module_t *mods;
    int n_mods;
} w64_walk_table_t;

/* 0 when W64_WALK is unset or empty, or when its value is not 60, 80 or 120 (which is logged once); otherwise
 * 60, 80 or 120. */
int w64_walk_option(void);

/* Changes the bytes of the game's own table in `img` when `option` is 60, 80 or 120. Called once for every
 * module as it is mapped; for the whole startup it logs at most one line (w64_walk_done closes it). Returns 0
 * when it changed them or when there was nothing to do, -1 when it refused (the module is not in the table, or
 * a site does not hold the expected bytes). */
int w64_walk_apply(uint8_t *img, size_t size, uint32_t time_date_stamp, uint32_t size_of_image, int option);

/* Closes the startup: if w64_walk_apply was called and no module matched the table, writes the one line that
 * says so. Then forgets this startup. */
void w64_walk_done(void);

/* The same with an explicit table (test_walk.c); it logs the reason on every refusal. */
int w64_walk_apply_table(const w64_walk_table_t *tab, uint8_t *img, size_t size, uint32_t time_date_stamp,
                         uint32_t size_of_image, int option);
