/*
 * win_2019.c - imports of Unity 2019.4's UnityPlayer.dll / GameAssembly.dll and of their plug-ins that
 * later engine versions no longer have. The set is the same in the six Final Fantasy Pixel Remaster
 * games (tools/missing_imports.py). Hardware and services that do not exist here answer "nothing there".
 */
#define _GNU_SOURCE
#include "w64.h"
#include <time.h>
#include <unistd.h>

static void ret0(CPU *c) { RET(0); }
static void ret1(CPU *c) { RET(1); }
static void mmsys_err(CPU *c) { RET(2); }                         /* MMSYSERR_BADDEVICEID */

/* kernel32 */
static void GetDiskFreeSpaceExA_(CPU *c)
{
    uint64_t big = 64ull << 30;
    for (int i = 1; i < 4; i++) if (w64_arg(c, i)) wr64(w64_arg(c, i), big);
    RET(1);
}
static void GetLogicalDriveStringsW_(CPU *c)                      /* "C:\" and the closing NUL */
{
    static const uint16_t d[] = { 'C', ':', '\\', 0, 0 };
    if (AU(0) < 5 || !A(1)) RET(5);
    memcpy(AP(1), d, sizeof d);
    RET(4);
}
static void GlobalMemoryStatus_(CPU *c)                           /* MEMORYSTATUS: two DWORDs, then SIZE_Ts */
{
    uint8_t *b = AP(0);
    uint64_t ps = (uint64_t)sysconf(_SC_PAGESIZE), tot = (uint64_t)sysconf(_SC_PHYS_PAGES) * ps,
             av = (uint64_t)sysconf(_SC_AVPHYS_PAGES) * ps, v = 0x7FFFFFFE0000ull;
    uint32_t h[2] = { 56, tot ? (uint32_t)(100 - av * 100 / tot) : 50 };
    memcpy(b, h, 8);
    memcpy(b + 8, &tot, 8); memcpy(b + 16, &av, 8); memcpy(b + 24, &tot, 8); memcpy(b + 32, &av, 8);
    memcpy(b + 40, &v, 8); memcpy(b + 48, &v, 8);
    RETV();
}
static void ExpandEnvironmentStringsA_(CPU *c)
{
    size_t n = strlen(AS(0)) + 1;
    if (A(1) && n <= AU(2)) memcpy(AP(1), AP(0), n);
    RET(n);
}
static void TerminateThread_(CPU *c) { w64_log("[thread] TerminateThread(%#llx) ignored", (unsigned long long)A(0)); RET(1); }
static void CreateIoCompletionPort_(CPU *c)
{
    w64_log("[k32] CreateIoCompletionPort from %#llx: not supported", (unsigned long long)rd64(c->rsp));
    w64_set_last_error(50);
    RET(0);
}
static void GetQueuedCompletionStatus_(CPU *c)
{
    if (A(3)) wr64(A(3), 0);
    uint32_t ms = (uint32_t)w64_arg(c, 4);
    usleep(ms > 100 ? 100000 : ms * 1000);
    w64_set_last_error(258);                                      /* WAIT_TIMEOUT */
    RET(0);
}

/* user32 */
static void MessageBoxW_(CPU *c)
{
    char *t = A(1) ? w16_to_utf8(AW(1), -1) : strdup(""), *h = A(2) ? w16_to_utf8(AW(2), -1) : strdup("");
    w64_log("[msgbox] %s: %s", h, t);
    w64_failure_msgbox(h, t);
    free(t); free(h);
    RET(1);                                                       /* IDOK */
}
static void GetMessageTime_(CPU *c)
{
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    RET((int64_t)(int32_t)(ts.tv_sec * 1000 + ts.tv_nsec / 1000000));
}
static void GetMessagePos_(CPU *c)                                /* the cursor position, packed */
{
    w64_fn f = w64_find("USER32.dll", "GetCursorPos");
    uint32_t pt[2] = { 0, 0 };
    if (f) {
        uint64_t rcx = c->rcx, rsp = c->rsp;
        c->rcx = (uint64_t)(uintptr_t)pt; f(c);
        c->rcx = rcx; c->rsp = rsp;
    }
    RET((uint64_t)((pt[1] & 0xFFFF) << 16 | (pt[0] & 0xFFFF)));
}
static void GetProcessWindowStation_(CPU *c) { RET(0x5E570001u); }
static void GetUserObjectInformationW_(CPU *c)                    /* (obj, index, buf, len, *needed): an interactive station */
{
    if (AI(1) == 1 && A(2) && AU(3) >= 12) { uint32_t f[3] = { 0, 0, 1 /* WSF_VISIBLE */ }; memcpy(AP(2), f, 12); RET(1); }
    if (w64_arg(c, 4)) wr32(w64_arg(c, 4), 0);
    RET(0);
}

/* ws2_32: offline */
static void sock_err(CPU *c) { w64_fn f = w64_find("WS2_32.dll", "WSASetLastError"); (void)f; RET((int64_t)-1); }
static void wait_failed(CPU *c) { RET(0xFFFFFFFFu); }

/* ---- Resources.UnloadUnusedAssets, twice in a row ----
 * On every change of map FF I to V ask for it when they clear the old map and again when they drop its files. The
 * two run in consecutive frames, with the screen still black, and each of them walks every loaded object: half a
 * second on a phone. The second has nothing left to do (3,900 changes of map: it freed nothing in 99.4 % of them
 * and a single object in the rest, which goes with the next map), so the runtime answers it.
 * It is UnloadUnusedAssetsOperation::IntegrateMainThread, a virtual function, and all it does is
 *     GarbageCollectSharedAssets(this->[0x70], this->[0x71]); this->progress = 1.0f;
 *
 * The first one is not needed at every change of map either: what the last maps left behind can wait until it takes
 * some room. So it runs when the process has grown by UNLOAD_GROWN since the last time, or after UNLOAD_DOORS changes
 * of map without it (W64_UNLOAD_DOORS; 0 = at every change, as on Windows). That takes half a second from most doors.
 * Only its entry in the class's table is changed, and only in the UnityPlayer.dll that is known (2019.4.26f1). */
#define UNLOAD_ENTRY 0x1814dd140ull
#define UNLOAD_FN    0x1807abc00ull
#define UNLOAD_DOORS 8
#define UNLOAD_GROWN 128                                          /* MB */
__attribute__((weak)) long hp_gpu_mb(void) { return 0; }
static long memory_mb(void)                                       /* resident + what the graphics driver holds for us */
{
    long all = 0, res = 0;
    FILE *f = fopen("/proc/self/statm", "r");
    if (f) { if (fscanf(f, "%ld %ld", &all, &res) != 2) res = 0; fclose(f); }
    return (long)((uint64_t)res * (uint64_t)sysconf(_SC_PAGESIZE) >> 20) + hp_gpu_mb();
}
static void UnloadUnusedAssets_again(CPU *c)
{
    static uint64_t last; static long after; static int doors, limit = -1, say;
    uint8_t *op = AP(0);
    uint64_t now = w64_now_ns();
    float done = 1.0f;
    if (limit < 0) {
        const char *e = getenv("W64_UNLOAD_DOORS");
        limit = e && *e ? atoi(e) : UNLOAD_DOORS;
        say = w64_trace || getenv("HP_STUTTER");
    }
    if (last && now - last < 250000000ull) {
        memcpy(op + 0x6c, &done, 4);
        last = now;
        if (w64_trace) w64_log("[unity] unused assets: asked again, nothing to do");
        RETV();
    }
    long mb = memory_mb();
    if (last && doors < limit && mb - after < UNLOAD_GROWN) {
        doors++;
        memcpy(op + 0x6c, &done, 4);
        last = w64_now_ns();
        if (say) w64_log("[unity] unused assets: left for later (%d), %ld MB, %+ld since the last time", doors, mb, mb - after);
        RETV();
    }
    w64_call(c, UNLOAD_FN, 1, (uint64_t)(uintptr_t)op);
    last = w64_now_ns();
    after = memory_mb();
    if (say) w64_log("[unity] unused assets: cleaned after %d, %ld MB -> %ld MB, %.0f ms", doors, mb, after, (double)(last - now) / 1e6);
    doors = 0;
    RETV();
}
void w64_unity_2019_tune(void)                                    /* (modules.c, once the modules are in memory) */
{
    static const uint8_t code[] = { 0x40, 0x53, 0x48, 0x83, 0xEC, 0x20, 0x0F, 0xB6, 0x51, 0x71, 0x48, 0x8B, 0xD9, 0x0F, 0xB6, 0x49, 0x70, 0xE8 };
    w64_module_t *m = w64_module_find("UnityPlayer.dll");
    if (!m || m->base != 0x180000000ull || UNLOAD_ENTRY + 8 > m->base + m->size || getenv("W64_UNLOAD_TWICE")) return;
    if (rd64(UNLOAD_ENTRY) != UNLOAD_FN || memcmp((void *)(uintptr_t)UNLOAD_FN, code, sizeof code)) return;
    wr64(UNLOAD_ENTRY, w64_hostfn("UnloadUnusedAssets", UnloadUnusedAssets_again));
}

#define K "KERNEL32.dll"
#define U "USER32.dll"
#define W "WINMM.dll"
#define G "OPENGL32.dll"
#define S "WS2_32.dll"
#define V "ADVAPI32.dll"
static const w64_export_t exports_2019[] = {
    { K, "GetDiskFreeSpaceExA", GetDiskFreeSpaceExA_ }, { K, "GetLogicalDriveStringsW", GetLogicalDriveStringsW_ },
    { K, "GlobalMemoryStatus", GlobalMemoryStatus_ }, { K, "ExpandEnvironmentStringsA", ExpandEnvironmentStringsA_ },
    { K, "TerminateThread", TerminateThread_ },
    { K, "CreateIoCompletionPort", CreateIoCompletionPort_ }, { K, "GetQueuedCompletionStatus", GetQueuedCompletionStatus_ },
    { K, "VerifyVersionInfoA", ret1 }, { K, "SetConsoleMode", ret0 }, { K, "ReadConsoleInputW", ret0 }, { K, "FlushConsoleInputBuffer", ret0 },
    { U, "MessageBoxW", MessageBoxW_ }, { U, "GetMessageTime", GetMessageTime_ }, { U, "GetMessagePos", GetMessagePos_ },
    { U, "GetProcessWindowStation", GetProcessWindowStation_ }, { U, "GetUserObjectInformationW", GetUserObjectInformationW_ },
    { W, "waveInAddBuffer", mmsys_err }, { W, "waveInClose", mmsys_err }, { W, "waveInPrepareHeader", mmsys_err }, { W, "waveInReset", mmsys_err },
    { W, "waveInStart", mmsys_err }, { W, "waveInUnprepareHeader", mmsys_err }, { W, "waveOutClose", mmsys_err }, { W, "waveOutGetPosition", mmsys_err },
    { W, "waveOutPrepareHeader", mmsys_err }, { W, "waveOutReset", mmsys_err }, { W, "waveOutUnprepareHeader", mmsys_err }, { W, "waveOutWrite", mmsys_err },
    { G, "wglCreateContext", ret0 }, { G, "wglDeleteContext", ret0 }, { G, "wglGetCurrentContext", ret0 }, { G, "wglGetCurrentDC", ret0 },
    { G, "wglGetProcAddress", ret0 }, { G, "wglMakeCurrent", ret0 },
    { "SETUPAPI.dll", "SetupDiGetDeviceInterfaceDetailW", ret0 },
    { S, "#103", ret0 }, { S, "#108", sock_err }, { S, "#51", ret0 }, { S, "#52", ret0 }, { S, "#53", ret0 },
    { S, "WSACloseEvent", ret1 }, { S, "WSARecvFrom", sock_err }, { S, "WSAResetEvent", ret1 }, { S, "WSASetEvent", ret1 },
    { S, "WSAWaitForMultipleEvents", wait_failed }, { S, "getnameinfo", sock_err },
    { V, "CryptAcquireContextA", ret0 }, { V, "CryptImportKey", ret0 }, { V, "CryptDestroyKey", ret1 }, { V, "CryptEncrypt", ret0 },
    { V, "RegisterEventSourceW", ret0 }, { V, "ReportEventW", ret0 }, { V, "DeregisterEventSource", ret1 },
    { 0 }
};
__attribute__((constructor(102))) static void win_2019_init(void) { w64_register(exports_2019); }
