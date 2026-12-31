/*
 * w64_jit.c - Clean-room bridge between the Win64 runtime (CPU / eh64 / HLE / DXVK COM)
 * and the on-device Cranelift ARM64/x86-64 JIT backend (libninahjit.so / jit/).
 *
 * Compiled when W64_LAZY_JIT=1 (zero statically lifted game code in the APK).
 */
#ifdef W64_LAZY_JIT
#define _GNU_SOURCE
#include "w64.h"
#include "eh64.h"
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <signal.h>
#include <stdatomic.h>
#include <ucontext.h>

/* ---- exact C ABI matching jit/src/cpu.rs ---- */
#define SE_OK 0
#define SE_RETURN_PREDICTION_CAP64 256

typedef struct {
    uint64_t base, size;
    uint8_t *data;
    int32_t writable, _pad;
} SeRegion;

typedef struct {
    uint64_t guest_return, guest_rsp_after;
    void *host_continuation;
} SeReturnPrediction64;

typedef struct SeCpu SeCpu;
typedef int32_t (*SeDispatchFn64)(SeCpu *, uint64_t);
typedef int32_t (*SeNtFn64)(SeCpu *);
typedef int32_t (*SeCpuidFn64)(void *, uint32_t, uint32_t, uint32_t *);
typedef int32_t (*SeXgetbvFn64)(void *, uint32_t, uint64_t *);

struct SeCpu {
    uint64_t r[16];
    uint64_t rip;
    uint64_t flags;
    uint64_t defined_flags;
    uint8_t  xmm[16][16];
    SeRegion *regions;
    size_t   region_count;
    uint64_t steps;
    uint64_t step_limit;
    int32_t  error;
    int32_t  _pad0;
    SeDispatchFn64 dispatch;
    uint32_t call_depth;
    uint32_t call_limit;
    uint64_t gs_base;
    void    *platform_context;
    SeCpuidFn64  cpuid;
    SeXgetbvFn64 xgetbv;
    uint32_t last_error;
    uint32_t mxcsr;
    void    *execution_context;
    void    *safepoint;
    SeReturnPrediction64 return_predictions[SE_RETURN_PREDICTION_CAP64];
    uint32_t return_prediction_depth;
    uint32_t return_prediction_overflow;
    uint64_t return_prediction_hits;
    uint64_t return_prediction_misses;
    void    *region_gate;
    size_t  *region_count_shared;
};

_Static_assert(sizeof(SeCpu) == 6704, "SeCpu size mismatch with jit/src/cpu.rs");
_Static_assert(offsetof(SeCpu, rip) == 128, "SeCpu.rip offset mismatch");
_Static_assert(offsetof(SeCpu, xmm) == 152, "SeCpu.xmm offset mismatch");
_Static_assert(offsetof(SeCpu, dispatch) == 448, "SeCpu.dispatch offset mismatch");
_Static_assert(offsetof(SeCpu, gs_base) == 464, "SeCpu.gs_base offset mismatch");
_Static_assert(offsetof(SeCpu, mxcsr) == 500, "SeCpu.mxcsr offset mismatch");

/* Rust exports from jit/src/lib.rs */
extern void w64_jit_set_eh_hook(void *eh_call_fn);
#ifdef __aarch64__
extern int32_t w64_jit_misaligned(uintptr_t pc, uint64_t *regs);
#endif
extern int32_t w64_jit_init(uint64_t image_base, const uint8_t *image_bytes, size_t image_size);
extern int32_t w64_jit_add_image(uint64_t image_base, const uint8_t *image_bytes, size_t image_size);
extern int32_t w64_jit_call(SeCpu *c, uint64_t target);
extern int32_t w64_jit_call_raw(SeCpu *c, uint64_t target);
extern void w64_jit_stats(uint64_t *compiled_out, uint64_t *cached_out);
extern void w64_jit_open_cache(const char *cache_dir, char id[17]);
extern void w64_jit_translate_ahead(const uint8_t *list, size_t size, int32_t requested_threads, uint32_t pause_ms, void (*done)(uint32_t count, uint32_t ms, uint32_t threads, uint32_t pause_ms));

extern void dispatch(CPU *c, uint64_t target);

/* ---- register sync between w64 CPU and Cranelift SeCpu ---- */
static inline void sync_w64_to_se(SeCpu *sc, const CPU *c)
{
    memcpy(sc->r, &c->rax, 16 * sizeof(uint64_t));
    sc->rip = c->rip;
    uint64_t fl = 2;
    if (c->cf) fl |= 1;
    if (c->pf) fl |= 4;
    if (c->af) fl |= 16;
    if (c->zf) fl |= 64;
    if (c->sf) fl |= 128;
    if (c->of) fl |= 2048;
    sc->flags = fl;
    sc->defined_flags = 0x8D5;
    memcpy(sc->xmm, c->xmm, 16 * 16);
    sc->mxcsr = c->mxcsr ? c->mxcsr : 0x1F80u;
    sc->gs_base = (uint64_t)(uintptr_t)w64_teb;
}

static inline void sync_se_to_w64(CPU *c, const SeCpu *sc)
{
    memcpy(&c->rax, sc->r, 16 * sizeof(uint64_t));
    c->rip = sc->rip;
    uint64_t fl = sc->flags;
    c->cf = (fl & 1) != 0;
    c->pf = (fl & 4) != 0;
    c->af = (fl & 16) != 0;
    c->zf = (fl & 64) != 0;
    c->sf = (fl & 128) != 0;
    c->of = (fl & 2048) != 0;
    memcpy(c->xmm, sc->xmm, 16 * 16);
    c->mxcsr = sc->mxcsr;
}

/* Match AOT do_cpuid() in cpu64.h (baseline x86-64 + SSE2, ECX=0) so Unity 6, IL2CPP,
 * CRT, and Burst take the exact verified baseline 128-bit SSE2 paths without SSE4.2/AVX. */
static int32_t se_cpuid_cb(void *ctx, uint32_t leaf, uint32_t subleaf, uint32_t *out)
{
    (void)ctx; (void)subleaf;
    out[0] = out[1] = out[2] = out[3] = 0;
    switch (leaf) {
    case 0:
        out[0] = 1;
        out[1] = 0x756e6547u; /* "Genu" */
        out[3] = 0x49656e69u; /* "ineI" */
        out[2] = 0x6c65746eu; /* "ntel" */
        break;
    case 1:
        out[0] = 0x000306A9u;
        out[1] = 0x00040800u;
        out[2] = 0u;
        out[3] = (1u << 0) | (1u << 4) | (1u << 5) | (1u << 6) | (1u << 8) | (1u << 11)
               | (1u << 15) | (1u << 23) | (1u << 24) | (1u << 25) | (1u << 26);
        break;
    case 0x80000000u:
        out[0] = 0x80000001u;
        break;
    case 0x80000001u:
        out[2] = 1u;
        out[3] = (1u << 29) | (1u << 20) | (1u << 11);
        break;
    default:
        break;
    }
    return 1;
}

static int32_t se_xgetbv_cb(void *ctx, uint32_t xcr, uint64_t *out)
{
    (void)ctx;
    *out = (xcr == 0) ? 0x3ull : 0ull; /* x87 + SSE */
    return 1;
}

/* Called by Cranelift JIT when a guest CALL/JMP lands outside PE images
 * (HLE sentinels 0xE5E3xxxx, DXVK native COM vtables, or return sentinel 0). */
int w64_dispatch_light(CPU *c, uint64_t target, uint64_t *r);
static int32_t se_dispatch_bridge(SeCpu *sc, uint64_t target)
{
    CPU *c = (CPU *)sc->execution_context;
    if (!c) c = w64_cpu();
    uint64_t ret_addr = rd64(sc->r[4]);
    if (w64_dispatch_light(c, target, sc->r)) {
        sc->r[4] += 8;
        sc->rip = ret_addr;
        return SE_OK;
    }
    sync_se_to_w64(c, sc);
    dispatch(c, target);
    sync_w64_to_se(sc, c);
    sc->rip = ret_addr;
    return SE_OK;
}

/* C++ EH3/EH4 landing-pad wrapper invoked by Cranelift JIT ONLY for functions whose .pdata
 * unwind info has UNW_FLAG_EHANDLER or UNW_FLAG_UHANDLER (~3% of functions). */
static int32_t w64_jit_eh_call(SeCpu *sc, uint64_t func_va, SeNtFn64 func)
{
    /* _setjmp: bionic's setjmp also saves the signal mask, a system call on every entry of such a
     * function (40 % of the main thread's time while a game loads, measured on a Snapdragon 8 Gen 2). */
    es3_ehframe_t ef;
    jmp_buf jb;
    uint32_t saved_depth = sc->call_depth;
    uint64_t resume_pc = 0;
    es3_eh_push(&ef, func_va, &jb);
    for (;;) {
        if (_setjmp(jb) == 0) {
            int32_t rc = resume_pc ? w64_jit_call_raw(sc, resume_pc) : func(sc);
            es3_eh_pop(&ef);
            return rc;
        }
        /* es3_eh_throw caught an exception in func_va and unwound w64 CPU *c! */
        CPU *c = (CPU *)sc->execution_context;
        if (!c) c = w64_cpu();
        w64_guest_enter();
        sc->call_depth = saved_depth;
        sc->error = SE_OK;
        sync_w64_to_se(sc, c);
        resume_pc = ef.resume;
    }
}

static int g_jit_ready;

#ifdef __aarch64__
/* A load or store with order (LDAPUR, STLUR) must stay within 16 aligned bytes. The translator does the others. */
static struct sigaction g_old_sigbus;
static void on_sigbus(int sig, siginfo_t *si, void *ucv)
{
    static _Atomic unsigned count;
    ucontext_t *uc = ucv;
    int32_t r = si->si_code == BUS_ADRALN ? w64_jit_misaligned(uc->uc_mcontext.pc, (uint64_t *)uc->uc_mcontext.regs) : 0;
    if (r == 1) {
        uc->uc_mcontext.pc += 4;
        unsigned n = atomic_fetch_add(&count, 1) + 1;
        if ((n & (n - 1)) == 0) w64_log("[jit] misaligned accesses: %u", n);
    }
    if (r) return;
    if (g_old_sigbus.sa_flags & SA_SIGINFO) g_old_sigbus.sa_sigaction(sig, si, ucv);
    else signal(sig, SIG_DFL);      /* (it will happen again) */
}
#endif

/* The functions that each game is known to use (assets/functions/<name>.bin, tools/function_list.py) are translated while it
 * starts, so that it seldom has to wait for one. The name is the TimeDateStamp and the SizeOfImage of
 * GameAssembly.dll, not the build id: a few bytes that a player has changed (UnityPlayer.dll for changed bundles, walk.c) give
 * another build id, and the addresses still fit. What a list has beyond the code that is there is not translated.
 * How hard it pushes: W64_AHEAD=0 turns it off, 1..12 is that many threads, and unset/empty/anything else is the factory
 * count (1; jit/src/ahead.rs). W64_AHEAD_PAUSE is ms slept between batches (factory 100, 0 removes the pause, clamped
 * to 1000 in C and again in Rust). */
#define W64_AHEAD_FACTORY_PAUSE_MS 100u
#define W64_AHEAD_MAX_PAUSE_MS 1000u
__attribute__((weak)) void *w64_read_asset(const char *name, size_t *size) { (void)name; (void)size; return NULL; }
static void ahead_done(uint32_t count, uint32_t ms, uint32_t threads, uint32_t pause_ms)
{
    w64_log("[jit] %u functions translated ahead in %u ms (%u threads, pause %u ms)", count, ms, threads, pause_ms);
}
/* -1 = off (W64_AHEAD=0), 0 = factory, 1..12 = that many threads. Non-numeric or out of range is the factory. */
static int32_t parse_ahead_threads(void)
{
    const char *e = getenv("W64_AHEAD");
    if (!e || !*e) return 0;
    char *end = NULL;
    long v = strtol(e, &end, 10);
    if (end == e || !end || *end != '\0') return 0;
    if (v == 0) return -1;
    if (v >= 1 && v <= 12) return (int32_t)v;
    return 0;
}
/* 0..=1000 ms; unset/empty/invalid uses the factory pause (100 ms). */
static uint32_t parse_ahead_pause(void)
{
    const char *e = getenv("W64_AHEAD_PAUSE");
    if (!e || !*e) return W64_AHEAD_FACTORY_PAUSE_MS;
    char *end = NULL;
    long v = strtol(e, &end, 10);
    if (end == e || !end || *end != '\0' || v < 0) return W64_AHEAD_FACTORY_PAUSE_MS;
    if (v > (long)W64_AHEAD_MAX_PAUSE_MS) return W64_AHEAD_MAX_PAUSE_MS;
    return (uint32_t)v;
}
static void translate_ahead(void)
{
    int32_t requested_threads = parse_ahead_threads();
    if (requested_threads < 0) return;
    uint32_t pause_ms = parse_ahead_pause();
    const w64_module_t *game = w64_module_find("GameAssembly.dll");
    if (!game) return;
    char name[64];
    size_t size = 0;
    snprintf(name, sizeof name, "functions/%08x%08x.bin", rd32(game->base + rd32(game->base + 0x3c) + 8), (uint32_t)game->size);
    void *list = w64_read_asset(name, &size);
    if (list) w64_jit_translate_ahead(list, size, requested_threads, pause_ms, ahead_done);
    else w64_log("[jit] no %s: nothing is translated ahead", name);
    free(list);
}

int w64_jit_setup(const char *userdir)
{
#ifdef __aarch64__
    struct sigaction sa = { .sa_sigaction = on_sigbus, .sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESTART };
    sigaction(SIGBUS, &sa, &g_old_sigbus);
#endif
    if (g_nmods <= 0) return -1;
    char cdir[1200];
    snprintf(cdir, sizeof cdir, "%s/jit_cache", userdir && *userdir ? userdir : ".");
    mkdir(cdir, 0777);
    w64_jit_set_eh_hook((void *)(uintptr_t)w64_jit_eh_call);
    if (w64_jit_init(g_mods[0].base, (const uint8_t *)(uintptr_t)g_mods[0].base,
                     (size_t)g_mods[0].size) != 0) {
        w64_log("[jit] w64_jit_init failed");
        return -1;
    }
    for (int i = 1; i < g_nmods; i++) {
        if (w64_jit_add_image(g_mods[i].base, (const uint8_t *)(uintptr_t)g_mods[i].base,
                              (size_t)g_mods[i].size) != 0) {
            w64_log("[jit] w64_jit_add_image failed for %s", g_mods[i].spec->name);
            return -1;
        }
    }
    char id[17];
    w64_jit_open_cache(cdir, id);
    uint64_t comp = 0, cached = 0;
    w64_jit_stats(&comp, &cached);
    w64_log("[jit] ready: %d images, build %s, %llu functions from %s", g_nmods, id, (unsigned long long)cached, cdir);
    g_jit_ready = 1;
    translate_ahead();
    return 0;
}

static __thread SeCpu *t_secpu;
/* Debugging: the registers as the compiled code last stored them, and the guest return addresses above rsp. */
static __thread SeCpu *t_cur;
uint64_t w64_jit_cur_rsp(void) { return t_cur ? t_cur->r[4] : 0; }      /* prof.c */
void w64_jit_dump_cpu(void)
{
    static const char *n[16] = { "rax", "rcx", "rdx", "rbx", "rsp", "rbp", "rsi", "rdi", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15" };
    SeCpu *s = t_cur;
    if (!s) return;
    for (int i = 0; i < 16; i += 4)
        w64_log("[jit] %s %#llx %s %#llx %s %#llx %s %#llx", n[i], (unsigned long long)s->r[i], n[i + 1], (unsigned long long)s->r[i + 1],
                n[i + 2], (unsigned long long)s->r[i + 2], n[i + 3], (unsigned long long)s->r[i + 3]);
    uint64_t top = w64_teb ? rd64((uint64_t)(uintptr_t)w64_teb + 8) : 0;
    int k = 0;
    for (uint64_t p = s->r[4]; p + 8 <= top && k < 40 && p < s->r[4] + 0x8000; p += 8) {
        uint64_t v = rd64(p);
        w64_module_t *m = w64_module_by_va(v);
        if (m && v > m->base + 0x1000 && v < m->base + m->size) { w64_log("[jit]   [rsp+%#llx] %#llx", (unsigned long long)(p - s->r[4]), (unsigned long long)v); k++; }
    }
}

int w64_jit_dispatch(CPU *c, uint64_t target)
{
    if (!g_jit_ready) return 0;
    SeCpu *sc = t_secpu;
    int nested = (sc != NULL);
    SeCpu local_sc;
    if (!sc) {
        sc = calloc(1, sizeof(SeCpu));
        t_secpu = sc;
    } else {
        /* Nested host->guest callback (e.g. WndProc, TLS callback, catch funclet):
         * use a fresh frame-local SeCpu so outer SeCpu call_depth/error stay intact. */
        memset(&local_sc, 0, sizeof local_sc);
        sc = &local_sc;
    }
    sc->dispatch = se_dispatch_bridge;
    sc->cpuid = se_cpuid_cb;
    sc->xgetbv = se_xgetbv_cb;
    sc->call_limit = 16384;
    sc->step_limit = UINT64_MAX;
    sc->error = SE_OK;
    sc->execution_context = c;
    /* The cache of indirect call targets (jit/src/cpu.rs, offset 528) starts empty; entry 0 is the one
     * a call to address 0 would find, so it needs a target that matches nothing. */
    if (!*(uint64_t *)((char *)sc + 528)) *(uint64_t *)((char *)sc + 528) = 1;
    sync_w64_to_se(sc, c);

    SeCpu *outer = t_cur;
    t_cur = sc;
    int32_t rc = w64_jit_call(sc, target);
    t_cur = outer;
    sync_se_to_w64(c, sc);
    (void)nested;
    if (rc != SE_OK) {
        w64_fatal(c, "[jit] execution error rc=%d err=%d target=%#llx rip=%#llx",
                  rc, sc->error, (unsigned long long)target, (unsigned long long)sc->rip);
    }
    return 1;
}
#endif /* W64_LAZY_JIT */
