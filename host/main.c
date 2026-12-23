/*
 * main.c - the runtime as a Linux x86-64 program, for tests: maps the modules of a game and runs them through the translator.
 *
 * usage: ffprhost <game dir> [user dir]
 * env:   W64_TRACE=1|2|3, W64_LOGFILE, W64_ARGS, W64_ENV, W64_TIMEOUT (s), W64_HARD_IMPORTS=1
 */
#define _GNU_SOURCE
#include "w64.h"
#include <pthread.h>
#include <signal.h>
#include <sys/stat.h>
#include <unistd.h>

extern __thread uint8_t *w64_teb;
CPU *w64_cpu(void);

/* W64_ASSETS=<folder>: what the Android app carries in its assets. */
void *w64_read_asset(const char *name, size_t *size)
{
    const char *dir = getenv("W64_ASSETS");
    char p[1200];
    snprintf(p, sizeof p, "%s/%s", dir ? dir : ".", name);
    FILE *f = fopen(p, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    rewind(f);
    void *d = malloc((size_t)n + 1);
    *size = d ? fread(d, 1, (size_t)n, f) : 0;
    fclose(f);
    return d;
}

void w64_jit_dump_cpu(void);
void w64_shutdown(int code)
{
    w64_log("[host] exit %d", code);
    w64_failure_closed();
    fflush(stderr);
    _exit(code);
}

#include <execinfo.h>
#include <ucontext.h>
static void on_fault(int sig, siginfo_t *si, void *uc)
{
    static volatile int again;
    if (again++) _exit(128 + sig);
#ifdef __x86_64__
    {
        const greg_t *g = ((ucontext_t *)uc)->uc_mcontext.gregs;
        void *pc = (void *)g[REG_RIP], *bt[40];
        w64_log("[host] host pc %p tid %#llx", pc, (unsigned long long)w64_thread_id());
#ifdef W64_LAZY_JIT
        extern uint64_t w64_jit_find_host(uintptr_t pc, uintptr_t *host_entry);
        uintptr_t he = 0;
        uint64_t va = w64_jit_find_host((uintptr_t)pc, &he);
        if (va) {
            char b[512]; int o = 0;
            w64_log("[host] in guest function %#llx, host entry %#llx + %#llx", (unsigned long long)va, (unsigned long long)he, (unsigned long long)((uintptr_t)pc - he));
            for (int i = -48; i < 32; i++) o += snprintf(b + o, sizeof b - (size_t)o, "%s%02x", i ? "" : " | ", ((uint8_t *)pc)[i]);
            w64_log("[host] code %s", b);
            w64_log("[host] rax %llx rcx %llx rdx %llx rbx %llx rsp %llx rbp %llx rsi %llx rdi %llx", g[REG_RAX], g[REG_RCX], g[REG_RDX], g[REG_RBX], g[REG_RSP], g[REG_RBP], g[REG_RSI], g[REG_RDI]);
            w64_log("[host] r8 %llx r9 %llx r10 %llx r11 %llx r12 %llx r13 %llx r14 %llx r15 %llx", g[REG_R8], g[REG_R9], g[REG_R10], g[REG_R11], g[REG_R12], g[REG_R13], g[REG_R14], g[REG_R15]);
            w64_jit_dump_cpu();
        }
#endif
        int n = backtrace(bt, 40);
        char **s = backtrace_symbols(bt, n);
        for (int i = 2; s && i < n; i++) w64_log("[host]   %s", s[i]);
    }
#endif
    { const char *w64_current_hostfn(void); w64_log("[host] signal %d at address %p (last host function: %s)", sig, si->si_addr, w64_current_hostfn()); }
    if (w64_teb) w64_backtrace(w64_cpu());
    fflush(stderr);
    _exit(128 + sig);
}

static void *timeout_thread(void *arg)
{
    int secs = (int)(intptr_t)arg;
    sleep((unsigned)secs);
    w64_log("[host] timeout after %d s", secs);
    w64_shutdown(0);
    return NULL;
}

static void *game_thread(void *arg)
{
    (void)arg;
    if (w64_load(w64_gamedir)) w64_shutdown(2);
    int r = w64_run_entry();
    w64_shutdown(r);
    return NULL;
}

int main(int argc, char **argv)
{
    if (argc < 2) {
        fprintf(stderr, "usage: %s <game dir> [user dir]\n", argv[0]);
        return 2;
    }
    realpath(argv[1], w64_gamedir);
    if (argc > 2) { mkdir(argv[2], 0777); realpath(argv[2], w64_userdir); }
    else { snprintf(w64_userdir, sizeof w64_userdir, "%s/.ninahuser", getenv("HOME") ? getenv("HOME") : "/tmp"); mkdir(w64_userdir, 0777); }
    if (getenv("W64_TRACE")) w64_trace = atoi(getenv("W64_TRACE"));
    { extern int g_eh_trace; if (getenv("W64_EH_TRACE")) g_eh_trace = 1; }
    if (chdir(w64_gamedir)) {}
    w64_log("[host] game %s, user %s", w64_gamedir, w64_userdir);
    w64_failure_start(0);

    static uint8_t altstack[1 << 16];
    stack_t ss = { .ss_sp = altstack, .ss_size = sizeof altstack };
    sigaltstack(&ss, NULL);
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_sigaction = on_fault;
    sa.sa_flags = SA_SIGINFO | SA_ONSTACK;
    sigaction(SIGSEGV, &sa, NULL);
    sigaction(SIGBUS, &sa, NULL);
    sigaction(SIGILL, &sa, NULL);
    sigaction(SIGFPE, &sa, NULL);
    sigaction(SIGABRT, &sa, NULL);

    pthread_t th;
    if (getenv("W64_TIMEOUT")) pthread_create(&th, NULL, timeout_thread, (void *)(intptr_t)atoi(getenv("W64_TIMEOUT")));
    /* The lifted code keeps every guest call as a host C frame: run it on a large stack. */
    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 512u << 20);
    pthread_create(&th, &at, game_thread, NULL);
    pthread_join(th, NULL);
    return 0;
}
