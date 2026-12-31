/*
 * test_walk_later.c - test_walk.sh: checks FF V and FF VI SetCameraRTScale patches (SCALE_5 / SCALE_6)
 * and the W64_WALK_WORLD display-side compensation patches on this machine's x86-64 CPU.
 *
 * Default (W64_WALK_WORLD unset): variant 1 is applied ONLY in FF VI with option 80 ("same speed").
 * FF V, FF VI with options 60 (75 %) and 120 (150 %), and I-IV keep type 4 (kBirdViewPreRender) at 1x.
 * W64_WALK_WORLD=0 disables the default; W64_WALK_WORLD=1..4 override it in V and VI.
 *
 * With W64_WALK_WORLD=1..4 (or default FF VI + option 80): type 4 is tripled too, and the display-side
 * readers of rt.width / rt.height are divided by 3:
 *   - FF6 0x34774C / FF5 0x3720FC (OnRTScaleChanged): [rsi+0x18] = (baseH * scale) / (rt.height / 3)
 *   - FF6 0x3483CB+0x3483DD / FF5 0x372B1B+0x372B2D (GetTexHeight): (float)(rt.height / 3), null -> 0
 *   - FF6 0x34840B+0x34841D / FF5 0x372B5B+0x372B6D (GetTexWidth):  (float)(rt.width / 3),  null -> 0
 *   - FF6 0x346A9E / 0x347553 (FlatBird UV #1/#2): replace 2nd rt.get_height() with rt.height / 3
 *
 * This test executes both sides on the real CPU and requires factor_tex * factor_display == 1.0
 * for the world map advance (12.6 at 80 [same speed], 9.45 at 60 [75 %], 18.9 at 120 [150 %]).
 * It also asserts that patching only one side fails the invariant, and checks the default policy.
 */
#include "../runtime/src/walk.c"

#include <math.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char g_last_log[512];
void w64_log(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(g_last_log, sizeof g_last_log, fmt, ap);
    va_end(ap);
    printf("    log: %s\n", g_last_log);
}

#ifdef _WIN32
__declspec(dllimport) void *__stdcall VirtualAlloc(void *, size_t, unsigned long, unsigned long);
static uint8_t *alloc_code(size_t n) { return VirtualAlloc(NULL, n, 0x3000, 0x40); }
#else
#include <sys/mman.h>
static uint8_t *alloc_code(size_t n)
{
    void *p = mmap(NULL, n, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    return p == MAP_FAILED ? NULL : p;
}
#endif

typedef struct {
    uint64_t rax, rbx, rcx, rdx, rsi, rdi, rbp, r8, r9, r14, r15;
    float xmm0, xmm1, xmm2, xmm6;
    uint8_t stack[0x80];
} regs_t;

regs_t g_r;
void *g_code;
void run_later_code(void);
void run_later_back(void);

__asm__(".intel_syntax noprefix\n"
        ".text\n"
        ".globl run_later_code\n"
        ".globl run_later_back\n"
        "run_later_code:\n"
        "    push rbx\n push rbp\n push rsi\n push rdi\n push r12\n push r13\n push r14\n push r15\n"
        "    sub rsp, 0x80\n"
        "    lea r12, [rip+g_r]\n"
        "    lea rsi, [r12+0x68]\n mov rdi, rsp\n mov ecx, 16\n rep movsq\n"
        "    movss xmm0, [r12+0x58]\n movss xmm1, [r12+0x5C]\n"
        "    movss xmm2, [r12+0x60]\n movss xmm6, [r12+0x64]\n"
        "    mov rax, [r12+0x00]\n mov rbx, [r12+0x08]\n mov rcx, [r12+0x10]\n mov rdx, [r12+0x18]\n"
        "    mov rsi, [r12+0x20]\n mov rdi, [r12+0x28]\n mov rbp, [r12+0x30]\n mov r8,  [r12+0x38]\n"
        "    mov r9,  [r12+0x40]\n mov r14, [r12+0x48]\n mov r15, [r12+0x50]\n"
        "    jmp qword ptr [rip+g_code]\n"
        "run_later_back:\n"
        "    mov [r12+0x00], rax\n mov [r12+0x08], rbx\n mov [r12+0x10], rcx\n mov [r12+0x18], rdx\n"
        "    mov [r12+0x20], rsi\n mov [r12+0x28], rdi\n mov [r12+0x30], rbp\n mov [r12+0x38], r8\n"
        "    mov [r12+0x40], r9\n  mov [r12+0x48], r14\n mov [r12+0x50], r15\n"
        "    movss [r12+0x58], xmm0\n movss [r12+0x5C], xmm1\n"
        "    movss [r12+0x60], xmm2\n movss [r12+0x64], xmm6\n"
        "    mov rsi, rsp\n lea rdi, [r12+0x68]\n mov ecx, 16\n rep movsq\n"
        "    add rsp, 0x80\n"
        "    pop r15\n pop r14\n pop r13\n pop r12\n pop rdi\n pop rsi\n pop rbp\n pop rbx\n"
        "    ret\n"
        ".att_syntax\n");

static int g_fail, g_checks;
static void check(int ok, const char *what)
{
    g_checks++;
    if (!ok) g_fail++;
    printf("%s  %s\n", ok ? "ok  " : "FAIL", what);
}

static void put_exit(uint8_t *p)
{
    p[0] = 0xFF; p[1] = 0x25; memset(p + 2, 0, 4);
    uint64_t back = (uint64_t)(uintptr_t)run_later_back;
    memcpy(p + 6, &back, 8);
}

static void set_env_var(const char *name, const char *val)
{
#ifdef _WIN32
    _putenv_s(name, val ? val : "");
#else
    if (val && *val) setenv(name, val, 1);
    else unsetenv(name);
#endif
}

static const w64_walk_change_t *find_change(const w64_walk_change_t *list, int n, uint32_t rva)
{
    for (int i = 0; i < n; i++)
        if (list[i].rva == rva) return &list[i];
    return NULL;
}

static int advance_matches(double combined_factor)
{
    /* Launcher.java: 80 = same speed (12.6), 60 = 75 % (9.45), 120 = 150 % (18.9). */
    static const struct { int option; double want; } opts[] = { { 80, 12.6 }, { 60, 9.45 }, { 120, 18.9 } };
    for (int i = 0; i < 3; i++) {
        double got = opts[i].want * combined_factor;
        if (fabs(got - opts[i].want) > 0.05 * opts[i].want) return 0;
    }
    return 1;
}

static void check_advance(const char *label, double combined_factor)
{
    /* Launcher.java: 80 = same speed (12.6), 60 = 75 % (9.45), 120 = 150 % (18.9). */
    static const struct { int option; double want; } opts[] = { { 80, 12.6 }, { 60, 9.45 }, { 120, 18.9 } };
    for (int i = 0; i < 3; i++) {
        double got = opts[i].want * combined_factor;
        char msg[180];
        snprintf(msg, sizeof msg, "%s option %d: %.2f points/frame (want %.2f, combined factor %.3f)",
                 label, opts[i].option, got, opts[i].want, combined_factor);
        check(fabs(got - opts[i].want) <= 0.05 * opts[i].want, msg);
    }
}

/* Run WORLD_TEXDIM_26 + WORLD_TEXDIM_JE (is_null=0 with eax=dim, or is_null=1 jumping to +0x22). */
static float run_texdim(uint8_t *buf, int dim, int is_null)
{
    size_t q = 0;
    buf[q++] = 0x48; buf[q++] = 0x83; buf[q++] = 0xEC; buf[q++] = 0x28; /* sub rsp, 0x28 */
    buf[q++] = 0x85; buf[q++] = 0xC9;                                   /* test ecx, ecx */
    buf[q++] = WORLD_TEXDIM_JE[0];
    buf[q++] = WORLD_TEXDIM_JE[1];                                      /* exact 0x22 offset! */
    memset(buf + q, 0x90, 16);                                          /* 16 bytes between je and body, matching real DLL */
    q += 16;
    memcpy(buf + q, WORLD_TEXDIM_26, sizeof WORLD_TEXDIM_26);
    /* Entry trampoline at buf + 0x100: call buf via r10 (do NOT clobber eax=dim!); jmp run_later_back */
    uint8_t *entry = buf + 0x100;
    size_t e = 0;
    entry[e++] = 0x49; entry[e++] = 0xBA; /* mov r10, imm64 */
    uint64_t fn = (uint64_t)(uintptr_t)buf;
    memcpy(entry + e, &fn, 8); e += 8;
    entry[e++] = 0x41; entry[e++] = 0xFF; entry[e++] = 0xD2; /* call r10 */
    put_exit(entry + e);

    memset(&g_r, 0, sizeof g_r);
    g_r.rax = (uint64_t)(uint32_t)dim;
    g_r.rcx = is_null ? 0u : 1u;
    g_code = entry;
    run_later_code();
    return g_r.xmm0;
}

int main(void)
{
    uint8_t *buf = alloc_code(0x1000);
    if (!buf) { printf("FAIL  no executable memory\n"); return 1; }
    static uint32_t fmt_depth[2] = { 8u, 0x18u };

    const w64_walk_change_t *c6 = find_change(g_changes_6, (int)(sizeof g_changes_6 / sizeof g_changes_6[0]), 0x51ECC0);
    const w64_walk_change_t *c5 = find_change(g_changes_5, (int)(sizeof g_changes_5 / sizeof g_changes_5[0]), 0x473DE0);
    check(c6 != NULL && c6->len == 49, "FF6 SCALE_6 entry exists with len 49");
    check(c5 != NULL && c5->len == 50, "FF5 SCALE_5 entry exists with len 50");
    if (!c6 || !c5) return 1;

    /* 1. Raw env parser (world_variant) and default policy (world_variant_for) */
    set_env_var("W64_WALK_WORLD", "");
    check(world_variant() == 0, "W64_WALK_WORLD unset -> raw variant 0");
    check(world_variant_for(6, 80) == 1, "default (unset): FF6 option 80 (same speed) -> variant 1");
    check(world_variant_for(6, 60) == 0, "default (unset): FF6 option 60 (75 %) -> variant 0");
    check(world_variant_for(6, 120) == 0, "default (unset): FF6 option 120 (150 %) -> variant 0");
    for (int g = 1; g <= 5; g++) {
        static const int opts[] = { 60, 80, 120 };
        for (int i = 0; i < 3; i++) {
            char msg[128];
            snprintf(msg, sizeof msg, "default (unset): FF%d option %d -> variant 0", g, opts[i]);
            check(world_variant_for(g, opts[i]) == 0, msg);
        }
    }
    set_env_var("W64_WALK_WORLD", "0");
    check(world_variant() == 0, "W64_WALK_WORLD=0 -> variant 0");
    check(world_variant_for(6, 80) == 0, "W64_WALK_WORLD=0 disables default for FF6 option 80");
    check(world_variant_for(5, 80) == 0, "W64_WALK_WORLD=0 keeps FF5 option 80 at variant 0");
    set_env_var("W64_WALK_WORLD", "9");
    check(world_variant() == 0 && strstr(g_last_log, "not 1..4") != NULL, "W64_WALK_WORLD=9 -> variant 0 and logged");
    check(world_variant_for(6, 80) == 0, "W64_WALK_WORLD=9 -> FF6 option 80 stays variant 0");
    set_env_var("W64_WALK_WORLD", "");

    /* Run default FF6 SCALE_6 with 238x134 */
    memcpy(buf, c6->put, c6->len);
    put_exit(buf + c6->len);
    g_code = buf;
    double factor4_6_off = 0;
    for (int type = 0; type <= 4; type++) {
        int mult = (type == 1) ? 3 : 1;
        memset(&g_r, 0, sizeof g_r);
        g_r.rax = (uint64_t)(uintptr_t)fmt_depth;
        g_r.rbx = (uint64_t)type;
        g_r.rbp = 238;
        g_r.r14 = 134;
        run_later_code();
        uint64_t depth, method;
        memcpy(&depth, g_r.stack + 0x20, 8);
        memcpy(&method, g_r.stack + 0x28, 8);
        char msg[128];
        snprintf(msg, sizeof msg, "FF6 default SCALE_6 type=%d: 238x134 -> %dx%d (got %llux%llu)",
                 type, 238 * mult, 134 * mult, (unsigned long long)g_r.rdx, (unsigned long long)g_r.r8);
        check((int)g_r.rdx == 238 * mult && (int)g_r.r8 == 134 * mult &&
              (uint32_t)g_r.r9 == 8u && depth == 0x18u && method == 0, msg);
        if (type == 4) factor4_6_off = (double)g_r.r8 / 134.0;
    }
    check_advance("FF6 default", factor4_6_off);

    /* Run default FF5 SCALE_5 with 320x180 */
    memcpy(buf, c5->put, c5->len);
    put_exit(buf + c5->len);
    g_code = buf;
    double factor4_5_off = 0;
    for (int type = 0; type <= 4; type++) {
        int mult = (type == 1) ? 3 : 1;
        memset(&g_r, 0, sizeof g_r);
        g_r.rax = (uint64_t)(uintptr_t)fmt_depth;
        g_r.rdi = (uint64_t)type;
        g_r.r15 = 320;
        g_r.rsi = 180;
        run_later_code();
        uint64_t depth, method;
        memcpy(&depth, g_r.stack + 0x20, 8);
        memcpy(&method, g_r.stack + 0x28, 8);
        char msg[128];
        snprintf(msg, sizeof msg, "FF5 default SCALE_5 type=%d: 320x180 -> %dx%d (got %llux%llu)",
                 type, 320 * mult, 180 * mult, (unsigned long long)g_r.rdx, (unsigned long long)g_r.r8);
        check((int)g_r.rdx == 320 * mult && (int)g_r.r8 == 180 * mult &&
              (uint32_t)g_r.r9 == 8u && depth == 0x18u && method == 0, msg);
        if (type == 4) factor4_5_off = (double)g_r.r8 / 180.0;
    }
    check_advance("FF5 default", factor4_5_off);

    /* 2. W64_WALK_WORLD enabled: check world_variant() and world_variant_for() for 1..4 */
    for (int v = 1; v <= 4; v++) {
        char s[4];
        snprintf(s, sizeof s, "%d", v);
        set_env_var("W64_WALK_WORLD", s);
        char msg[96];
        snprintf(msg, sizeof msg, "W64_WALK_WORLD=%s -> variant %d", s, v);
        check(world_variant() == v, msg);
        static const int opts[] = { 60, 80, 120 };
        for (int i = 0; i < 3; i++) {
            snprintf(msg, sizeof msg, "W64_WALK_WORLD=%s overrides FF6 option %d -> %d", s, opts[i], v);
            check(world_variant_for(6, opts[i]) == v, msg);
            snprintf(msg, sizeof msg, "W64_WALK_WORLD=%s overrides FF5 option %d -> %d", s, opts[i], v);
            check(world_variant_for(5, opts[i]) == v, msg);
        }
    }
    set_env_var("W64_WALK_WORLD", "");

    /* 3. Execute texture side (SCALE_6_WORLD / SCALE_5_WORLD) */
    memcpy(buf, SCALE_6_WORLD, sizeof SCALE_6_WORLD);
    put_exit(buf + sizeof SCALE_6_WORLD);
    g_code = buf;
    double tex_f6 = 0;
    for (int type = 0; type <= 4; type++) {
        int mult = (type == 1 || type == 4) ? 3 : 1;
        memset(&g_r, 0, sizeof g_r);
        g_r.rax = (uint64_t)(uintptr_t)fmt_depth;
        g_r.rbx = (uint64_t)type;
        g_r.rbp = 238;
        g_r.r14 = 134;
        run_later_code();
        char msg[128];
        snprintf(msg, sizeof msg, "FF6 SCALE_6_WORLD type=%d: 238x134 -> %dx%d (got %llux%llu)",
                 type, 238 * mult, 134 * mult, (unsigned long long)g_r.rdx, (unsigned long long)g_r.r8);
        check((int)g_r.rdx == 238 * mult && (int)g_r.r8 == 134 * mult, msg);
        if (type == 4) tex_f6 = (double)g_r.r8 / 134.0;
    }

    memcpy(buf, SCALE_5_WORLD, sizeof SCALE_5_WORLD);
    put_exit(buf + sizeof SCALE_5_WORLD);
    g_code = buf;
    double tex_f5 = 0;
    for (int type = 0; type <= 4; type++) {
        int mult = (type == 1 || type == 4) ? 3 : 1;
        memset(&g_r, 0, sizeof g_r);
        g_r.rax = (uint64_t)(uintptr_t)fmt_depth;
        g_r.rdi = (uint64_t)type;
        g_r.r15 = 320;
        g_r.rsi = 180;
        run_later_code();
        char msg[128];
        snprintf(msg, sizeof msg, "FF5 SCALE_5_WORLD type=%d: 320x180 -> %dx%d (got %llux%llu)",
                 type, 320 * mult, 180 * mult, (unsigned long long)g_r.rdx, (unsigned long long)g_r.r8);
        check((int)g_r.rdx == 320 * mult && (int)g_r.r8 == 180 * mult, msg);
        if (type == 4) tex_f5 = (double)g_r.r8 / 180.0;
    }

    /* 4. Execute display side: WORLD_RATIO_37 (FF6 0x34774C / FF5 0x3720FC) */
    static uint8_t obj[0x40];
    memset(obj, 0, sizeof obj);
    memcpy(buf, WORLD_RATIO_37, sizeof WORLD_RATIO_37);
    put_exit(buf + sizeof WORLD_RATIO_37);
    g_code = buf;

    float scaled_h6 = 134.0f * 0.73f;
    float orig_ratio6 = scaled_h6 / 134.0f;
    memset(&g_r, 0, sizeof g_r);
    g_r.rax = 134u * 3u;
    g_r.rsi = (uint64_t)(uintptr_t)obj;
    g_r.xmm6 = scaled_h6;
    run_later_code();
    float patched_ratio6 = 0;
    memcpy(&patched_ratio6, obj + 0x18, 4);
    check(fabsf(patched_ratio6 - orig_ratio6) < 1e-5f && fabsf(g_r.xmm2 + scaled_h6) < 1e-5f &&
          g_r.rcx == (uint64_t)(uintptr_t)obj && g_r.rdx == 0,
          "FF6 WORLD_RATIO_37: [rsi+0x18] matches 1x ratio (rt.h=402 -> 134)");
    double ratio_disp_f6 = (double)orig_ratio6 / (double)patched_ratio6; /* 1.0 when compensated, 3.0 when uncompensated */

    float scaled_h5 = 180.0f * 1.0f;
    float orig_ratio5 = scaled_h5 / 180.0f;
    memset(obj, 0, sizeof obj);
    memset(&g_r, 0, sizeof g_r);
    g_r.rax = 180u * 3u;
    g_r.rsi = (uint64_t)(uintptr_t)obj;
    g_r.xmm6 = scaled_h5;
    run_later_code();
    float patched_ratio5 = 0;
    memcpy(&patched_ratio5, obj + 0x18, 4);
    check(fabsf(patched_ratio5 - orig_ratio5) < 1e-5f && fabsf(g_r.xmm2 + scaled_h5) < 1e-5f &&
          g_r.rcx == (uint64_t)(uintptr_t)obj && g_r.rdx == 0,
          "FF5 WORLD_RATIO_37: [rsi+0x18] matches 1x ratio (rt.h=540 -> 180)");
    double ratio_disp_f5 = (double)orig_ratio5 / (double)patched_ratio5;

    /* 5. Execute display side: WORLD_TEXDIM_26 + WORLD_TEXDIM_JE (GetTexHeight / GetTexWidth) */
    float got_h6 = run_texdim(buf, 134 * 3, 0);
    float got_w6 = run_texdim(buf, 238 * 3, 0);
    float got_h5 = run_texdim(buf, 180 * 3, 0);
    float got_w5 = run_texdim(buf, 320 * 3, 0);
    float got_null = run_texdim(buf, 999, 1);
    check(fabsf(got_h6 - 134.0f) < 1e-4f, "FF6 GetTexHeight patched: 402 -> 134.0");
    check(fabsf(got_w6 - 238.0f) < 1e-4f, "FF6 GetTexWidth patched: 714 -> 238.0");
    check(fabsf(got_h5 - 180.0f) < 1e-4f, "FF5 GetTexHeight patched: 540 -> 180.0");
    check(fabsf(got_w5 - 320.0f) < 1e-4f, "FF5 GetTexWidth patched: 960 -> 320.0");
    check(got_null == 0.0f, "WORLD_TEXDIM null path returns 0.0f");

    double texdim_disp_f6 = (double)got_h6 / 134.0;
    double texdim_disp_f5 = (double)got_h5 / 180.0;

    /* 6. Execute FF6 FlatBird UV div3 (0x346A9E / 0x347553) */
    memcpy(buf, WORLD_FB_DIV3_32, sizeof WORLD_FB_DIV3_32);
    put_exit(buf + sizeof WORLD_FB_DIV3_32);
    g_code = buf;
    memset(&g_r, 0, sizeof g_r);
    g_r.rax = 134u * 3u;
    run_later_code();
    check(g_r.rax == 134u && g_r.rsi == 134u, "FF6 WORLD_FB_DIV3_32: 402 -> eax=134, esi=134");

    /* 7. Combined invariant: texture_factor * display_factor == 1.0 (in advance) */
    /* Both sides patched: tex=3x, display side returns 1/3 of tripled texture => combined = 3 * (1/3) = 1.0 */
    check_advance("FF6 both sides (ratio)", (tex_f6 / 3.0) * ratio_disp_f6);
    check_advance("FF5 both sides (ratio)", (tex_f5 / 3.0) * ratio_disp_f5);
    check_advance("FF6 both sides (texdim)", tex_f6 * (texdim_disp_f6 / 3.0));
    check_advance("FF5 both sides (texdim)", tex_f5 * (texdim_disp_f5 / 3.0));

    /* 8. Negative checks: patching ONLY one side must FAIL the advance invariant */
    check(!advance_matches(tex_f6 * 1.0), "Negative: FF6 texture-only (3x, no display comp) is rejected");
    check(!advance_matches(tex_f5 * 1.0), "Negative: FF5 texture-only (3x, no display comp) is rejected");
    check(!advance_matches(1.0 / 3.0),    "Negative: display-only (1x tex, /3 display) is rejected");

    /* 9. Check tables cover all expected variants and RVAs */
    check(sizeof g_world_6 / sizeof g_world_6[0] == 8, "g_world_6 has 8 entries");
    check(sizeof g_world_5 / sizeof g_world_5[0] == 6, "g_world_5 has 6 entries");
    check(g_world_6[0].rva == 0x51ECC0 && g_world_5[0].rva == 0x473DE0, "g_world SCALE RVAs match g_changes");

    /* 10. Check W64_WALK_WORLD=1 is ignored when W64_WALK is off */
    set_env_var("W64_WALK", "");
    set_env_var("W64_WALK_WORLD", "1");
    check(w64_walk_option() == 0 && strstr(g_last_log, "W64_WALK is off") != NULL,
          "W64_WALK_WORLD=1 with W64_WALK off -> option 0 and logged");
    set_env_var("W64_WALK_WORLD", "");

    printf("%d checks, %d failed\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}
