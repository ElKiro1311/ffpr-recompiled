/*
 * prof.c - sampling profiler of the game's main thread (debugging aid, off by default).
 *
 * W64_PROF=1 starts it with the game; W64_PROF_HZ sets the rate (default 500). A helper thread
 * interrupts the main thread with SIGPROF; the handler keeps the host pc, the Win32 function that
 * is running (if any) and the guest return addresses on the guest stack. One line per sample goes
 * to <user dir>/prof.txt:
 *
 *     <ms> <frame>:<cpu> <what> <return address> ...
 *
 * <what> is G<guest function>+<offset in its host code> for translated code, or H<Win32 function>@<library>+<offset> for
 * host code. tools/prof.py turns the file into tables with names.
 */
#define _GNU_SOURCE
#include "w64.h"
#include <dlfcn.h>
#include <pthread.h>
#include <sched.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>

#define NRET 72
static struct { volatile int state; uint64_t pc, lr; int64_t slot; int n, cpu; uint64_t ret[NRET]; } g_s;
static pid_t g_tid;
static uint64_t g_lo[16], g_hi[16];
static int g_n;

unsigned long hp_present_count(void);
int64_t w64_cur_slot(void);
const char *w64_slot_name(int64_t slot);
#ifdef W64_LAZY_JIT
uint64_t w64_jit_cur_rsp(void);
uint64_t w64_jit_find_host(uintptr_t pc, uintptr_t *host_entry);
#endif

/* Only addresses right behind a CALL count as return addresses. */
static int is_ret(uint64_t v)
{
    for (int i = 0; i < g_n; i++) {
        if (v < g_lo[i] + 8 || v >= g_hi[i]) continue;
        const uint8_t *p = (const uint8_t *)(uintptr_t)v;
        if (p[-5] == 0xE8) return 1;                                                /* call rel32 */
        if (p[-6] == 0xFF && p[-5] == 0x15) return 1;                               /* call [rip+x] */
        for (int k = 2; k <= 7; k++) if (p[-k] == 0xFF && ((p[-k + 1] >> 3) & 7) == 2) return 1;
        return 0;
    }
    return 0;
}

static void on_prof(int sig, siginfo_t *si, void *u)
{
    (void)sig; (void)si;
    if (g_s.state != 1) return;
    ucontext_t *uc = u;
#if defined(__aarch64__)
    g_s.pc = uc->uc_mcontext.pc; g_s.lr = uc->uc_mcontext.regs[30];
#else
    g_s.pc = (uint64_t)uc->uc_mcontext.gregs[REG_RIP]; g_s.lr = 0;
#endif
    g_s.slot = w64_cur_slot(); g_s.cpu = sched_getcpu();
    g_s.n = 0;
#ifdef W64_LAZY_JIT
    uint64_t sp = w64_jit_cur_rsp(), top = w64_teb ? rd64((uint64_t)(uintptr_t)w64_teb + 8) : 0;
    if (sp && sp < top && top - sp < (64u << 20)) {
        uint64_t end = sp + 0x6000 < top ? sp + 0x6000 : top;
        for (uint64_t p = sp & ~7ull; p + 8 <= end && g_s.n < NRET; p += 8) {
            uint64_t v = rd64(p);
            if (v >= g_lo[0] && is_ret(v)) g_s.ret[g_s.n++] = v;
        }
    }
#endif
    __atomic_store_n(&g_s.state, 2, __ATOMIC_RELEASE);
}

static void *prof_thread(void *arg)
{
    (void)arg;
    char path[1200];
    snprintf(path, sizeof path, "%s/prof.txt", w64_userdir);
    FILE *f = fopen(path, "w");
    if (!f) { w64_log("[prof] cannot write %s", path); return NULL; }
    const char *e = getenv("W64_PROF_HZ");
    int hz = e && atoi(e) > 0 ? atoi(e) : 500;
    w64_log("[prof] main thread %d, %d samples per second -> %s", (int)g_tid, hz, path);
    for (;;) {
        usleep((useconds_t)(1000000 / hz));
        __atomic_store_n(&g_s.state, 1, __ATOMIC_RELEASE);
        if (syscall(SYS_tgkill, getpid(), g_tid, SIGPROF)) break;
        int k = 0;
        while (__atomic_load_n(&g_s.state, __ATOMIC_ACQUIRE) != 2 && k++ < 2000) usleep(50);
        if (g_s.state != 2) continue;
        fprintf(f, "%llu %lu:%d ", (unsigned long long)(w64_now_ns() / 1000000u), hp_present_count(), g_s.cpu);
        uint64_t g = 0; uintptr_t he = 0;
#ifdef W64_LAZY_JIT
        g = w64_jit_find_host((uintptr_t)g_s.pc, &he);
#endif
        if (g) fprintf(f, "G%llx+%llx", (unsigned long long)g, (unsigned long long)(g_s.pc - he));
        else {
            Dl_info di;
            const char *nm = g_s.slot >= 0 ? w64_slot_name(g_s.slot) : NULL;
            if (dladdr((void *)(uintptr_t)g_s.pc, &di) && di.dli_fname) {
                const char *b = strrchr(di.dli_fname, '/');
                fprintf(f, "H%s@%s+%llx", nm ? nm : "-", b ? b + 1 : di.dli_fname, (unsigned long long)(g_s.pc - (uint64_t)(uintptr_t)di.dli_fbase));
            } else fprintf(f, "H%s@?+%llx", nm ? nm : "-", (unsigned long long)g_s.pc);
        }
        for (int i = 0; i < g_s.n; i++) fprintf(f, " %llx", (unsigned long long)g_s.ret[i]);
        fputc('\n', f);
        static int nfl; if (++nfl % 500 == 0) fflush(f);
    }
    fclose(f);
    return NULL;
}

/* Called on the game's main thread, before it enters the game. */
void w64_prof_start(void)
{
    const char *e = getenv("W64_PROF");
    if (!e || !atoi(e)) return;
    g_tid = (pid_t)syscall(SYS_gettid);
    for (int i = 0; i < g_nmods && g_n < 16; i++) { g_lo[g_n] = g_mods[i].base + 0x1000; g_hi[g_n++] = g_mods[i].base + g_mods[i].size; }
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = on_prof; sa.sa_flags = SA_SIGINFO | SA_RESTART | SA_ONSTACK;
    sigaction(SIGPROF, &sa, NULL);
    pthread_t th;
    pthread_create(&th, NULL, prof_thread, NULL);
}
