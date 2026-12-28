/*
 * test_walk_steps.c - test_walk.sh: the game's own table of runtime/src/walk.c, run on this machine's x86-64
 * CPU. No game is needed. A made-up image of the module (its SizeOfImage) holds at every site the bytes the
 * table says it has now; the table changes them; then:
 *  - 60 and 120 change exactly the bytes they changed before option 80 was redone, and no option changes none;
 *  - each new piece of 80 is executed with chosen registers and its results are checked;
 *  - walking and running are simulated frame by frame with the patched instructions, on a clock that jitters
 *    up to 2 ms: every frame must move 8 screen pixels walking and 16 running at 60 Hz, 4 and 8 at 120 Hz.
 * It fails on the table that only removed the position rounding (frames of 6 and 12 pixels).
 *
 * The numbers that come from the game (where the pieces end, the 3.0f in its read-only data, what comes
 * before 0x6074C8) are compared with the DLL by check_walk_table.py. Exit 0 only if every check passes.
 */
#include "../runtime/src/walk.c" /* for g_sites */

#include <math.h>
#include <stddef.h>

void w64_log(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    printf("    log: ");
    vprintf(fmt, ap);
    printf("\n");
    va_end(ap);
}

#ifdef _WIN32
__declspec(dllimport) void *__stdcall VirtualAlloc(void *, size_t, unsigned long, unsigned long);
static uint8_t *alloc_code(size_t n) { return VirtualAlloc(NULL, n, 0x3000 /* commit | reserve */, 0x40 /* rwx */); }
#else
#include <sys/mman.h>
static uint8_t *alloc_code(size_t n)
{
    void *p = mmap(NULL, n, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    return p == MAP_FAILED ? NULL : p;
}
#endif

/* The registers a piece starts with and leaves, and 0x200 bytes of stack at [rsp]. */
typedef struct {
    uint64_t rax, rcx, rdx, rbx, rbp, rsi, r8, r9;                    /* 0x00 .. 0x38 */
    float xmm0[4], xmm1[4], xmm6[4], xmm7[4], xmm8[4], xmm9[4];       /* 0x40 .. 0x90 */
    uint8_t stack[0x200];                                             /* 0xa0 */
} regs_t;
_Static_assert(offsetof(regs_t, xmm0) == 0x40 && offsetof(regs_t, stack) == 0xa0, "offsets used by run_code");

regs_t g_r;
void *g_code;
void run_code(void);      /* loads g_r and jumps to g_code */
void run_code_back(void); /* the piece jumps here: registers and stack go back to g_r */

__asm__(".intel_syntax noprefix\n"
        ".text\n"
        ".globl run_code\n"
        ".globl run_code_back\n"
        "run_code:\n"
        "    push rbx\n push rbp\n push rsi\n push rdi\n push r12\n push r13\n push r14\n push r15\n"
        "    sub rsp, 0xa8\n"
        "    movaps [rsp+0x00], xmm6\n movaps [rsp+0x10], xmm7\n movaps [rsp+0x20], xmm8\n"
        "    movaps [rsp+0x30], xmm9\n movaps [rsp+0x40], xmm10\n movaps [rsp+0x50], xmm11\n"
        "    movaps [rsp+0x60], xmm12\n movaps [rsp+0x70], xmm13\n movaps [rsp+0x80], xmm14\n"
        "    movaps [rsp+0x90], xmm15\n"
        "    sub rsp, 0x200\n"
        "    lea r12, [rip+g_r]\n"
        "    lea rsi, [r12+0xa0]\n mov rdi, rsp\n mov ecx, 64\n rep movsq\n"
        "    movups xmm0, [r12+0x40]\n movups xmm1, [r12+0x50]\n movups xmm6, [r12+0x60]\n"
        "    movups xmm7, [r12+0x70]\n movups xmm8, [r12+0x80]\n movups xmm9, [r12+0x90]\n"
        "    mov rax, [r12]\n mov rcx, [r12+8]\n mov rdx, [r12+16]\n mov rbx, [r12+24]\n"
        "    mov rbp, [r12+32]\n mov rsi, [r12+40]\n mov r8, [r12+48]\n mov r9, [r12+56]\n"
        "    jmp qword ptr [rip+g_code]\n"
        "run_code_back:\n"
        "    mov [r12], rax\n mov [r12+8], rcx\n mov [r12+16], rdx\n mov [r12+24], rbx\n"
        "    mov [r12+32], rbp\n mov [r12+40], rsi\n mov [r12+48], r8\n mov [r12+56], r9\n"
        "    movups [r12+0x40], xmm0\n movups [r12+0x50], xmm1\n movups [r12+0x60], xmm6\n"
        "    movups [r12+0x70], xmm7\n movups [r12+0x80], xmm8\n movups [r12+0x90], xmm9\n"
        "    mov rsi, rsp\n lea rdi, [r12+0xa0]\n mov ecx, 64\n rep movsq\n"
        "    add rsp, 0x200\n"
        "    movaps xmm6, [rsp+0x00]\n movaps xmm7, [rsp+0x10]\n movaps xmm8, [rsp+0x20]\n"
        "    movaps xmm9, [rsp+0x30]\n movaps xmm10, [rsp+0x40]\n movaps xmm11, [rsp+0x50]\n"
        "    movaps xmm12, [rsp+0x60]\n movaps xmm13, [rsp+0x70]\n movaps xmm14, [rsp+0x80]\n"
        "    movaps xmm15, [rsp+0x90]\n"
        "    add rsp, 0xa8\n"
        "    pop r15\n pop r14\n pop r13\n pop r12\n pop rdi\n pop rsi\n pop rbp\n pop rbx\n"
        "    ret\n"
        ".att_syntax\n");

#define SOI 0x2491000u
#define TS 0x67A0AAFAu
#define EXIT_STUB 0x1000u  /* jmp run_code_back */
#define ASPECT 0x2000u     /* the float the made-up Camera.get_aspect returns */
#define THREE 0x1AC8348u   /* 3.0f in the game's .rdata */
#define GET_ASPECT 0x10852D0u

static uint8_t *g_img;
static int g_fail, g_checks;

static void check(int ok, const char *what)
{
    g_checks++;
    if (!ok) g_fail++;
    printf("%s  %s\n", ok ? "ok  " : "FAIL", what);
}

static const w64_walk_site_t *site(uint32_t rva)
{
    for (int i = 0; i < g_walk_mods[0].n_sites; i++)
        if (g_sites[i].rva == rva) return &g_sites[i];
    return NULL;
}

/* 1 if 80 has its own bytes at this address */
static int patched(uint32_t rva)
{
    const w64_walk_site_t *s = site(rva);
    return s && memcmp(s->now, s->opt80, s->len) != 0;
}

static void image_now(void)
{
    for (int i = 0; i < g_walk_mods[0].n_sites; i++)
        memcpy(g_img + g_sites[i].rva, g_sites[i].now, g_sites[i].len);
}

static void put_jmp(uint32_t at, uint32_t to)
{
    int32_t rel = (int32_t)(to - (at + 5));
    g_img[at] = 0xE9;
    memcpy(g_img + at + 1, &rel, 4);
}

static void run(uint32_t rva)
{
    g_code = g_img + rva;
    run_code();
}

static float f32_at(uint32_t rva)
{
    float f;
    memcpy(&f, g_img + rva, 4);
    return f;
}

static void put_f32(uint32_t rva, float f) { memcpy(g_img + rva, &f, 4); }

/* ---- 60, 120 and no option: the same bytes as before option 80 was redone ---- */
typedef struct {
    uint32_t rva;
    int len;
    uint8_t b60[10], b120[10];
} before_t;

#define MAG(reg, a, b, c, d) { 0xC7, reg, 0xA4, 0x00, 0x00, 0x00, a, b, c, d }
static const before_t k_before[] = {
    { 0xE89FC3, 5, { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, { 0x0F, 0x1F, 0x44, 0x00, 0x00 } },
    { 0xE91C5B, 10, MAG(0x81, 0xEE, 0x43, 0xEA, 0x3F), MAG(0x81, 0xA6, 0xB5, 0x6D, 0x40) },
    { 0xE91C71, 10, MAG(0x81, 0xEE, 0x43, 0x6A, 0x3F), MAG(0x81, 0xEE, 0x43, 0xEA, 0x3F) },
    { 0xE91F22, 10, MAG(0x87, 0xEE, 0x43, 0xEA, 0x3F), MAG(0x87, 0xA6, 0xB5, 0x6D, 0x40) },
    { 0xE91F3A, 10, MAG(0x87, 0xEE, 0x43, 0x6A, 0x3F), MAG(0x87, 0xEE, 0x43, 0xEA, 0x3F) },
};

static void test_other_options(void)
{
    static const int options[] = { 0, 60, 120 };
    uint8_t *want = malloc(SOI);
    if (!want) { check(0, "memory for the expected image"); return; }
    for (int k = 0; k < 3; k++) {
        int opt = options[k];
        char what[96];
        image_now();
        int r = w64_walk_apply_table(&g_walk_table, g_img, SOI, TS, SOI, opt);
        memcpy(want, g_img, SOI);
        for (int i = 0; i < g_walk_mods[0].n_sites; i++)
            memcpy(want + g_sites[i].rva, g_sites[i].now, g_sites[i].len);
        for (size_t i = 0; opt && i < sizeof k_before / sizeof k_before[0]; i++)
            memcpy(want + k_before[i].rva, opt == 60 ? k_before[i].b60 : k_before[i].b120, k_before[i].len);
        snprintf(what, sizeof what, opt ? "option %d: the same bytes as before, and no others" : "no option: not a byte changes", opt);
        check(r == 0 && memcmp(g_img, want, SOI) == 0, what);
    }
    free(want);
}

/* ---- each new piece of 80 ---- */
static int image_scale(float w, float h, int *wo, int *ho)
{
    if (!patched(0x60BDC2)) { *wo = (int)w; *ho = (int)h; return 1; }
    memset(&g_r, 0, sizeof g_r);
    g_r.xmm7[0] = w;
    g_r.xmm6[0] = h;
    run(0x60BDC2);
    *wo = (int)(uint32_t)g_r.rdx;
    *ho = (int)(uint32_t)g_r.r8;
    return (int)g_r.r8 / (int)h;
}

static void test_field_image(void)
{
    static const int in[][4] = { /* width, height, width out, height out */
        { 320, 180, 960, 540 }, { 288, 180, 864, 540 }, { 420, 180, 1260, 540 },
        { 384, 216, 384, 216 }, { 640, 360, 640, 360 }, { 960, 540, 960, 540 }, { 1920, 1080, 1920, 1080 },
    };
    check(patched(0x60BDC2), "0x60BDC2 (field image) is in the table");
    if (!patched(0x60BDC2)) return;
    for (size_t i = 0; i < sizeof in / sizeof in[0]; i++) {
        char what[96];
        int w, h;
        image_scale((float)in[i][0], (float)in[i][1], &w, &h);
        uint64_t depth, method;
        memcpy(&depth, g_r.stack + 0x20, 8);
        memcpy(&method, g_r.stack + 0x28, 8);
        snprintf(what, sizeof what, "image %dx%d -> %dx%d, the other arguments as the game passes them",
                 in[i][0], in[i][1], in[i][2], in[i][3]);
        check(w == in[i][2] && h == in[i][3] && (uint32_t)g_r.r9 == 8 && depth == 0x18 && method == 0, what);
    }
}

static void test_touch(void)
{
    check(patched(0x607006), "0x607006 (touches) is in the table");
    if (!patched(0x607006)) return;
    for (int type = 0; type <= 4; type++) {
        char what[96];
        memset(&g_r, 0, sizeof g_r);
        g_r.rsi = (uint64_t)type;
        g_r.xmm8[0] = -12.5f; /* x, from the first Invoke */
        g_r.xmm0[0] = 101.25f; /* y, from the second */
        run(0x607006);
        float k = type == 1 ? 3.0f : 1.0f;
        snprintf(what, sizeof what, "touch of render type %d: x and y x%g", type, k);
        check(g_r.xmm8[0] == -12.5f * k && g_r.xmm9[0] == 101.25f * k && g_r.rsi == (uint64_t)type, what);
    }
}

static void test_save_picture(void)
{
    check(patched(0x6072E3) && patched(0x6074C6), "0x6072E3 and 0x6074C6 (save picture) are in the table");
    if (!patched(0x6072E3) || !patched(0x6074C6)) return;
    static uint8_t array[0x20 + 5 * 24];
    static const int ppu[] = { 1, 6, 2, 5, 3 }, div[] = { 6, 3, 3, 1, 2 }; /* by render type */
    for (int type = 0; type < 5; type++) {
        char what[96];
        uint8_t elem[16], rt[8];
        for (int i = 0; i < 16; i++) elem[i] = (uint8_t)(0x30 + i + type);
        memcpy(elem + 8, &ppu[type], 4);
        memcpy(array + 0x20 + type * 24, elem, 16);
        memset(&g_r, 0, sizeof g_r);
        memset(rt, 0x5A, sizeof rt);
        memcpy(g_r.stack + 0x50, rt, 8);
        g_r.rax = (uint64_t)ppu[type];
        g_r.r8 = (uint64_t)(uintptr_t)array;
        g_r.r9 = (uint64_t)type * 3;
        run(0x6072E3);
        snprintf(what, sizeof what, "save picture of PPU %d: divided by %d", ppu[type], div[type]);
        check((int)g_r.rax == div[type] && memcmp(g_r.xmm0, elem, 16) == 0 && memcmp(g_r.stack + 0x50, rt, 8) == 0,
              what);
    }
    /* cmp dword [rsp+0x68], 6 (0x6074C1), then the two bytes the table changes */
    memset(&g_r, 0, sizeof g_r);
    g_r.stack[0x68] = 6;
    run(0x6074C1);
    check(g_r.rax == 2, "save picture: the temporary image is destroyed for PPU 6 too");
}

static void test_blur(void)
{
    check(patched(0x932A33), "0x932A33 (menu blur) is in the table");
    if (!patched(0x932A33)) return;
    static const float d[] = { 0.0f, 1.0f, 0.3f, -2.0f };
    for (size_t i = 0; i < sizeof d / sizeof d[0]; i++) {
        char what[96];
        uint64_t rbx, rbp;
        memset(&g_r, 0, sizeof g_r);
        g_r.xmm6[0] = d[i];
        g_r.xmm7[0] = 123.0f;
        g_r.rbx = 0x1122334455667788u;
        g_r.rbp = 0x99AABBCCDDEEFF00u;
        run(0x932A33);
        memcpy(&rbx, g_r.stack + 0x50, 8);
        memcpy(&rbp, g_r.stack + 0x58, 8);
        snprintf(what, sizeof what, "blur %g -> %g, rbx and rbp saved, xmm7 = 0", d[i], 3 * d[i]);
        check(fabsf(g_r.xmm6[0] - 3 * d[i]) < 1e-6f && g_r.xmm7[0] == 0.0f && rbx == 0x1122334455667788u &&
                  rbp == 0x99AABBCCDDEEFF00u,
              what);
    }
}

static void test_narrow_screen(void)
{
    check(patched(0x6065FF), "0x6065FF (screen x on narrow screens) is in the table");
    if (!patched(0x6065FF)) return;
    for (int has = 0; has <= 1; has++) {
        char what[96];
        float screen[3] = { 480.0f, 7.0f, 1.0f }, given = 1.5f;
        memset(&g_r, 0, sizeof g_r);
        put_f32(ASPECT, 1.6f);
        g_r.rax = (uint64_t)(uintptr_t)screen;
        g_r.rbx = 0x1234;
        memcpy(g_r.stack + 0xe0, &given, 4);
        g_r.stack[0xe4] = (uint8_t)has;
        run(0x6065FF);
        snprintf(what, sizeof what, "screen x 480 -> 160, aspect %s", has ? "from the argument" : "from the camera");
        check(g_r.xmm9[0] == 160.0f && g_r.xmm0[0] == (has ? 1.5f : 1.6f) && g_r.rbx == 0x1234, what);
    }
}

/* timer after one frame: the patched instructions if 80 has them, the game's plain sum if not */
static float step(float timer, float dt)
{
    static uint8_t entity[0x100];
    if (!patched(0xE89FA6)) return timer + dt;
    memset(&g_r, 0, sizeof g_r);
    g_r.xmm0[0] = dt;
    g_r.xmm6[0] = timer;
    g_r.rbx = (uint64_t)(uintptr_t)entity;
    run(0xE89FA6);
    float t;
    memcpy(&t, entity + 0x74, 4);
    return t;
}

static void test_time(void)
{
    check(patched(0xE89FA6), "0xE89FA6 (frame time) is in the table");
    if (!patched(0xE89FA6)) return;
    static const float dt[] = { 0.0f, 0.0042f, 0.0083333f, 0.0125f, 0.0127f, 0.0166667f, 0.0207f, 0.0333333f, 0.3333f };
    static const int steps[] = { 0, 1, 1, 2 /* 1.5: to even */, 2, 2, 2, 4, 40 };
    for (size_t i = 0; i < sizeof dt / sizeof dt[0]; i++) {
        char what[96];
        float got = step(0.05f, dt[i]), want = (float)steps[i] / 120.0f + 0.05f;
        snprintf(what, sizeof what, "frame of %.4f s -> timer + %d/120 s", dt[i], steps[i]);
        check(got == want, what);
    }
}

/* ---- walking, frame by frame ---- */
static uint64_t g_seed;

static double uniform(double j) /* -j .. j */
{
    g_seed ^= g_seed << 13;
    g_seed ^= g_seed >> 7;
    g_seed ^= g_seed << 17;
    return j * (2.0 * (double)(g_seed >> 11) / 9007199254740992.0 - 1.0);
}

typedef struct {
    int frames, bad, min, max;
    double seconds; /* per cell */
} walk_t;

/* `cells` cells of 16 units, as FieldEntity walks them: timer += dt; at moveTime = 0.24 / magnification it
 * lands on the next cell and the rest is lost. A unit is 6 screen pixels; the image shows 1/scale of a unit. */
static walk_t walk(float mag, int scale, double hz, double jitter_ms, int ideal, int cells)
{
    walk_t r = { 0, 0, 1 << 30, 0, 0 };
    float move_time = 0.24f / mag;
    double t = 1.0 / hz, before = 0;
    long k = 0, px_before = 0;
    g_seed = 0x9E3779B97F4A7C15u;
    for (int c = 0; c < cells; c++) {
        float timer = 0;
        int done = 0;
        for (int guard = 0; !done && guard < 1000; guard++) {
            double now = (double)++k * t + uniform(jitter_ms / 1000.0);
            timer = step(timer, (float)(now - before));
            before = now;
            done = timer >= move_time;
            double pos = done ? (c + 1) * 16.0 : c * 16.0 + 16.0 * timer / move_time;
            long px = (long)floor(pos * scale + 0.5) * 6 / scale;
            int d = (int)(px - px_before);
            px_before = px;
            r.frames++;
            if (d != ideal) r.bad++;
            if (d < r.min) r.min = d;
            if (d > r.max) r.max = d;
        }
    }
    r.seconds = (double)k * t / cells;
    return r;
}

static void test_steps(void)
{
    static const double hzs[] = { 59.94, 60.0, 60.1, 120.0 }, jitters[] = { 0.0, 0.3, 1.0, 2.0 };
    static const struct { const char *name; uint32_t rva, rva2; int px; } kinds[] = {
        { "walking", 0xE91C71, 0xE91F3A, 8 },
        { "running", 0xE91C5B, 0xE91F22, 16 },
    };
    int w, h, scale = image_scale(320, 180, &w, &h);
    printf("the field image is %dx%d; frame time %s\n", w, h, patched(0xE89FA6) ? "rounded" : "as the clock gives it");
    for (int i = 0; i < 2; i++) {
        float mag = f32_at(kinds[i].rva + 6);
        check(mag == f32_at(kinds[i].rva2 + 6), "the two places of one speed hold the same number");
        for (int a = 0; a < 4; a++) {
            int ideal = hzs[a] < 100 ? kinds[i].px : kinds[i].px / 2;
            for (int b = 0; b < 4; b++) {
                walk_t r = walk(mag, scale, hzs[a], jitters[b], ideal, 300);
                char what[128];
                snprintf(what, sizeof what, "%s at %g Hz, clock +-%g ms: every frame %d px (%d of %d are not; %d to %d)",
                         kinds[i].name, hzs[a], jitters[b], ideal, r.bad, r.frames, r.min, r.max);
                check(r.bad == 0, what);
            }
        }
    }
    /* Not checked: rates that do not divide 120, where the rounded step is not the real one. */
    static const double other[] = { 30, 90, 144 };
    for (int a = 0; a < 3; a++) {
        walk_t r = walk(f32_at(0xE91C71 + 6), scale, other[a], 0.0, 0, 100);
        printf("info  at %g frames per second a walked cell takes %.3f s (the game's: 0.200 s)\n", other[a], r.seconds);
    }
}

int main(void)
{
    g_img = alloc_code(SOI);
    if (!g_img) { printf("FAIL  no executable memory\n"); return 1; }

    test_other_options();

    image_now();
    check(w64_walk_apply_table(&g_walk_table, g_img, SOI, TS, SOI, 80) == 0, "option 80 applies to the made-up image");

    /* what the pieces need around them: the game's 3.0f, the way back, a get_aspect, the cmp before 0x6074C6 */
    put_f32(THREE, 3.0f);
    g_img[EXIT_STUB] = 0xFF;
    g_img[EXIT_STUB + 1] = 0x25;
    memset(g_img + EXIT_STUB + 2, 0, 4);
    uint64_t back = (uint64_t)(uintptr_t)run_code_back;
    memcpy(g_img + EXIT_STUB + 6, &back, 8);
    static const uint8_t movss_ret[] = { 0xF3, 0x0F, 0x10, 0x05 };
    memcpy(g_img + GET_ASPECT, movss_ret, 4);
    int32_t rel = (int32_t)(ASPECT - (GET_ASPECT + 8));
    memcpy(g_img + GET_ASPECT + 4, &rel, 4);
    g_img[GET_ASPECT + 8] = 0xC3;
    put_jmp(0x60BDF9, EXIT_STUB);
    put_jmp(0x607028, EXIT_STUB);
    put_jmp(0x60731C, EXIT_STUB);
    put_jmp(0x932A61, EXIT_STUB);
    put_jmp(0x60662E, EXIT_STUB);
    put_jmp(0xE89FC8, EXIT_STUB);
    static const uint8_t cmp6[] = { 0x83, 0x7C, 0x24, 0x68, 0x06 }; /* cmp dword [rsp+0x68], 6 */
    memcpy(g_img + 0x6074C1, cmp6, sizeof cmp6);
    static const uint8_t mov1[] = { 0xB8, 1, 0, 0, 0 }, mov2[] = { 0xB8, 2, 0, 0, 0 };
    memcpy(g_img + 0x6074F0, mov1, 5); /* where the je goes */
    put_jmp(0x6074F5, EXIT_STUB);
    memcpy(g_img + 0x6074C8, mov2, 5); /* falling through, to Destroy */
    put_jmp(0x6074CD, EXIT_STUB);

    test_field_image();
    test_touch();
    test_save_picture();
    test_blur();
    test_narrow_screen();
    test_time();
    test_steps();

    printf("%d checks, %d failed\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}
