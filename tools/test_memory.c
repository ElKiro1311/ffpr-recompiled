/*
 * Host test for the real VirtualFree_ (runtime/src/k32_sync.c) and
 * w64_thread_attach / w64_thread_detach (runtime/src/core.c) code.
 *
 * The test script extracts those functions directly from k32_sync.c and core.c
 * into generated headers included below, so this tests the actual project code,
 * not a copy.
 */
#include <assert.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define TEB_STACK_BASE   0x08
#define TEB_STACK_LIMIT  0x10
#define TEB_SELF         0x30
#define TEB_PEB          0x60
#define TEB_PID          0x40
#define TEB_TID          0x48
#define TEB_TLS_PTR      0x58
#define TEB_TLS_EXP      0x1780
#define TEB_SIZE         0x2000
#define ERROR_NOT_ENOUGH_MEMORY 8

#define PROT_READ   1
#define PROT_WRITE  2
#define MAP_PRIVATE 2
#define MAP_ANONYMOUS 0x20
#define MAP_NORESERVE 0x4000
#define MAP_FIXED_NOREPLACE 0x100000
#define MAP_FAILED ((void *)-1)
#define MADV_DONTNEED 4
#define FALLOC_FL_PUNCH_HOLE 2
#define FALLOC_FL_KEEP_SIZE  1

typedef struct {
    uint64_t rcx, rdx, r8, r9, rax, rsp, rip;
    uint32_t mxcsr;
} CPU;

static uint64_t g_args[4];
#define A(i)  (g_args[(i)])
#define AU(i) ((uint32_t)g_args[(i)])
#define RET(v) do { c->rax = (uint64_t)(v); return; } while (0)

typedef struct { uint64_t base; } w64_module_t;
static __attribute__((unused)) w64_module_t *w64_module_by_va(uint64_t va) { (void)va; return NULL; }
static uint64_t rd64(uint64_t addr) {
    if (!addr) return 0;
    uint64_t v = 0;
    memcpy(&v, (const void *)(uintptr_t)addr, 8);
    return v;
}

/* Log capture */
static char g_last_logs[4096];
static int g_log_count;
static void w64_log(const char *fmt, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof buf, fmt, ap);
    va_end(ap);
    size_t used = strlen(g_last_logs);
    if (used + strlen(buf) + 2 < sizeof g_last_logs) {
        strcat(g_last_logs, buf);
        strcat(g_last_logs, "\n");
    }
    g_log_count++;
}
static void w64_fatal(CPU *c, const char *fmt, ...) {
    (void)c;
    va_list ap;
    va_start(ap, fmt);
    vfprintf(stderr, fmt, ap);
    va_end(ap);
    fputc('\n', stderr);
    abort();
}
static __attribute__((unused)) void w64_set_last_error(uint32_t e) { (void)e; }
static uint64_t w64_tls_array_new(void) { return 0xCAFE; }
static void w64_tls_array_free(uint64_t p) { (void)p; }

/* Simulated virtual address space to verify madvise/munmap calls deterministically on Windows & Linux. */
typedef struct {
    void *ptr;
    size_t size;
    int alive;
} sim_map_t;
static sim_map_t g_maps[64];
static int g_nmaps;
static int g_madvise_calls;
static void *g_last_madvise_addr;
static size_t g_last_madvise_sz;
static int g_munmap_calls;
static void *g_last_munmap_addr;
static size_t g_last_munmap_sz;
static void *g_force_next_mmap;

static void *sim_mmap(void *addr, size_t len, int prot, int flags, int fd, long off) {
    (void)addr; (void)prot; (void)flags; (void)fd; (void)off;
    void *p = g_force_next_mmap ? g_force_next_mmap : calloc(1, len ? len : 4096);
    g_force_next_mmap = NULL;
    if (!p) return MAP_FAILED;
    if (g_nmaps < 64) {
        g_maps[g_nmaps++] = (sim_map_t){ p, len, 1 };
    }
    return p;
}

static int sim_munmap(void *addr, size_t len) {
    g_munmap_calls++;
    g_last_munmap_addr = addr;
    g_last_munmap_sz = len;
    for (int i = 0; i < g_nmaps; i++) {
        if (g_maps[i].ptr == addr) {
            g_maps[i].alive = 0;
            return 0;
        }
    }
    return 0;
}

static int sim_madvise(void *addr, size_t len, int advice) {
    (void)advice;
    g_madvise_calls++;
    g_last_madvise_addr = addr;
    g_last_madvise_sz = len;
    /* Emulate MADV_DONTNEED: zero the bytes in any live backing buffer overlapping [addr, addr+len). */
    uintptr_t lo = (uintptr_t)addr, hi = lo + len;
    for (int i = 0; i < g_nmaps; i++) {
        if (!g_maps[i].alive) continue;
        uintptr_t mlo = (uintptr_t)g_maps[i].ptr;
        uintptr_t mhi = mlo + g_maps[i].size;
        uintptr_t clo = lo > mlo ? lo : mlo;
        uintptr_t chi = hi < mhi ? hi : mhi;
        if (clo < chi) memset((void *)clo, 0, chi - clo);
    }
    return 0;
}

static int sim_fallocate(int fd, int mode, long off, long len) {
    (void)fd; (void)mode; (void)off; (void)len;
    return 0;
}

#define mmap sim_mmap
#define munmap sim_munmap
#define madvise sim_madvise
#define fallocate sim_fallocate

/* Stubs for k32_sync.c arena */
static int g_arena_fd = -1;
static uint64_t g_arena_off;
static uint8_t *g_arena;
static int in_arena(void *p) { (void)p; return 0; }
static void arena_free(void *p, size_t n) { (void)p; (void)n; }

/* Minimal globals needed by extracted functions */
typedef struct vreg { uint64_t base, size; struct vreg *next; } vreg_t;
static vreg_t *g_vregs;
static pthread_mutex_t g_vmu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t w64_vmem_live;

static __thread uint8_t *w64_teb;
static uint8_t *g_peb;
static __thread CPU *t_cpu;
static __thread uint64_t t_stack_lo;
static __thread size_t t_stack_sz;
static atomic_uint g_next_tid = 0x1000;
static __thread uint64_t w64_preset_tid;
typedef struct { CPU *c; uint8_t *teb; volatile int64_t slot; uint64_t tid; volatile int suspend, parked; } treg_t;
static treg_t g_threads[256];
static int g_nthreads;
static int g_live_threads;
static __thread treg_t *t_reg;
static pthread_mutex_t g_slot_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_susp_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_susp_cv = PTHREAD_COND_INITIALIZER;
static void host_leave(int64_t sv) { (void)sv; }

static uint64_t guest_caller(CPU *c) { return c->rsp ? rd64(c->rsp) : 0; }

/* Include the exact functions extracted from runtime/src/k32_sync.c and runtime/src/core.c */
#include "extracted_virtualfree.inc"
#include "extracted_thread_stack.inc"

static void test_decommit_after_release_reused_addr(void) {
    memset(g_last_logs, 0, sizeof g_last_logs);
    g_madvise_calls = 0;
    CPU cpu;
    memset(&cpu, 0, sizeof cpu);
    uint64_t fake_ra = 0x180012340ull;
    cpu.rsp = (uint64_t)(uintptr_t)&fake_ra;

    /* 1. Allocate a 16 KB region A and register in g_vregs */
    uint8_t *buf = calloc(1, 0x4000);
    assert(buf != NULL);
    vreg_t *r = malloc(sizeof *r);
    r->base = (uint64_t)(uintptr_t)buf;
    r->size = 0x4000;
    r->next = g_vregs;
    g_vregs = r;
    w64_vmem_live += r->size;

    /* 2. Release region A via MEM_RELEASE (0x8000) */
    g_args[0] = (uint64_t)(uintptr_t)buf;
    g_args[1] = 0;
    g_args[2] = 0x8000;
    VirtualFree_(&cpu);
    assert(cpu.rax == 1);

    /* 3. Put a brand-new unrelated allocation B at the EXACT same address filled with 0xAA */
    memset(buf, 0xAA, 0x4000);
    g_maps[g_nmaps++] = (sim_map_t){ buf, 0x4000, 1 };

    /* 4. Ask for MEM_DECOMMIT (0x4000) on the old region A */
    g_args[0] = (uint64_t)(uintptr_t)buf;
    g_args[1] = 0x4000;
    g_args[2] = 0x4000;
    VirtualFree_(&cpu);

    if (g_madvise_calls != 0) {
        fprintf(stderr, "FAIL: stale MEM_DECOMMIT called madvise %d times!\n", g_madvise_calls);
        abort();
    }
    for (size_t i = 0; i < 0x4000; i++) {
        if (buf[i] != 0xAA) {
            fprintf(stderr, "FAIL: new mapping at %p was modified at offset %zu (got 0x%02x)\n",
                    (void *)buf, i, buf[i]);
            abort();
        }
    }
    assert(cpu.rax == 0);
    assert(strstr(g_last_logs, "outside live region ignored") != NULL);
    free(buf);
    printf("PASS [MEM_DECOMMIT after MEM_RELEASE does not touch reused address]\n");
}

static void test_decommit_clamped_to_live_region(void) {
    memset(g_last_logs, 0, sizeof g_last_logs);
    g_madvise_calls = 0;
    g_last_madvise_addr = NULL;
    g_last_madvise_sz = 0;
    CPU cpu;
    memset(&cpu, 0, sizeof cpu);
    uint64_t fake_ra = 0x180056780ull;
    cpu.rsp = (uint64_t)(uintptr_t)&fake_ra;

    /* Create a 32 KB backing buffer: [0..0x2000) guard before, [0x2000..0x6000) live vreg, [0x6000..0x8000) guard after */
    uint8_t *big = malloc(0x8000);
    assert(big != NULL);
    memset(big, 0xCC, 0x8000);
    g_maps[g_nmaps++] = (sim_map_t){ big, 0x8000, 1 };

    uint8_t *live = big + 0x2000;
    vreg_t *r = malloc(sizeof *r);
    r->base = (uint64_t)(uintptr_t)live;
    r->size = 0x4000;
    r->next = g_vregs;
    g_vregs = r;
    w64_vmem_live += r->size;

    /* Ask for MEM_DECOMMIT across the whole 32 KB */
    g_args[0] = (uint64_t)(uintptr_t)big;
    g_args[1] = 0x8000;
    g_args[2] = 0x4000;
    VirtualFree_(&cpu);

    assert(cpu.rax == 1);
    assert(g_madvise_calls == 1);
    assert(g_last_madvise_addr == live);
    assert(g_last_madvise_sz == 0x4000);
    assert(strstr(g_last_logs, "clamped") != NULL);
    /* Before and after must remain 0xCC; live region was zeroed */
    for (size_t i = 0; i < 0x2000; i++) assert(big[i] == 0xCC);
    for (size_t i = 0x2000; i < 0x6000; i++) assert(big[i] == 0x00);
    for (size_t i = 0x6000; i < 0x8000; i++) assert(big[i] == 0xCC);

    /* Cleanup vreg */
    g_args[0] = (uint64_t)(uintptr_t)live;
    g_args[1] = 0;
    g_args[2] = 0x8000;
    VirtualFree_(&cpu);
    free(big);
    printf("PASS [MEM_DECOMMIT clamps to live region]\n");
}

static void test_decommit_overflow_and_zero(void) {
    memset(g_last_logs, 0, sizeof g_last_logs);
    g_madvise_calls = 0;
    CPU cpu;
    memset(&cpu, 0, sizeof cpu);

    g_args[0] = 0x10000;
    g_args[1] = 0;
    g_args[2] = 0x4000;
    VirtualFree_(&cpu);
    assert(cpu.rax == 1 && g_madvise_calls == 0);

    g_args[0] = 0x10000;
    g_args[1] = UINT64_MAX;
    g_args[2] = 0x4000;
    VirtualFree_(&cpu);
    assert(cpu.rax == 1 && g_madvise_calls == 0);
    printf("PASS [MEM_DECOMMIT zero and UINT64_MAX size do not overflow]\n");
}

static void test_thread_detach_with_tampered_teb(void) {
    memset(g_last_logs, 0, sizeof g_last_logs);
    g_munmap_calls = 0;
    g_last_munmap_addr = NULL;
    g_last_munmap_sz = 0;

    uint8_t *fake_stack = calloc(1, 4096);
    assert(fake_stack != NULL);
    g_force_next_mmap = fake_stack;

    CPU *cpu = calloc(1, sizeof *cpu);
    w64_thread_attach(cpu);
    uint64_t orig_lo = (uint64_t)(uintptr_t)fake_stack;
    size_t orig_sz = 16u << 20;

    /* Tamper TEB stack bounds to point at an unrelated buffer */
    uint8_t other[64];
    memset(other, 0xEE, sizeof other);
    uint64_t bad_lo = (uint64_t)(uintptr_t)other;
    uint64_t bad_hi = bad_lo + 0x2000;
    memcpy(w64_teb + TEB_STACK_LIMIT, &bad_lo, 8);
    memcpy(w64_teb + TEB_STACK_BASE, &bad_hi, 8);

    w64_thread_detach();

    if (g_munmap_calls != 1 || g_last_munmap_addr != (void *)(uintptr_t)orig_lo || g_last_munmap_sz != orig_sz) {
        fprintf(stderr, "FAIL: w64_thread_detach unmapped (%p, %#zx) instead of original (%p, %#zx)\n",
                g_last_munmap_addr, g_last_munmap_sz, (void *)(uintptr_t)orig_lo, orig_sz);
        abort();
    }
    assert(strstr(g_last_logs, "differs from mmap") != NULL);
    free(fake_stack);
    printf("PASS [w64_thread_detach unmaps original mmap despite tampered TEB]\n");
}

int main(void) {
    test_decommit_after_release_reused_addr();
    test_decommit_clamped_to_live_region();
    test_decommit_overflow_and_zero();
    test_thread_detach_with_tampered_teb();
    printf("ALL memory safety tests passed.\n");
    return 0;
}
