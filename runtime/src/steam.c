/*
 * steam.c - steam_api64.dll for a device without a Steam client.
 *
 * The games use Steamworks.NET: the C entry points plus the flat API ("SteamAPI_ISteamUtils_GetAppID"),
 * looked up by name. They need a client to start, so this layer answers as an offline one: no cloud, no
 * overlay; the progress and the achievements stay on the device (achievements.c). W64_STEAM=none answers as if no client were running.
 * The game files still have to come from the player's own copy; nothing here unlocks or downloads them.
 */
#include "w64.h"
#include <pthread.h>
#include <time.h>

const char *w64_current_hostfn(void);

static int steam_fake(void)
{
    const char *m = getenv("W64_STEAM");
    return !(m && !strcmp(m, "none"));
}

/* The game's own id: it passes it to RestartAppIfNecessary; before that, by the executable's name. */
static uint32_t g_appid;
static uint32_t app_id(void)
{
    static const struct { const char *exe; uint32_t id; } ids[] = {
        { "FINAL FANTASY.exe", 1173770 }, { "FINAL FANTASY II.exe", 1173780 }, { "FINAL FANTASY III.exe", 1173790 },
        { "FINAL FANTASY IV.exe", 1173800 }, { "FINAL FANTASY V.exe", 1173810 }, { "FINAL FANTASY VI.exe", 1173820 } };
    if (g_appid) return g_appid;
    const char *e = strrchr(w64_exe_win(), '\\');
    e = e ? e + 1 : w64_exe_win();
    for (size_t i = 0; i < sizeof ids / sizeof *ids; i++) if (!strcasecmp(e, ids[i].exe)) return ids[i].id;
    return 480;
}
static void SteamAPI_RestartAppIfNecessary_(CPU *c) { g_appid = AU(0); RET(0); }
static void SteamInternal_SteamAPI_Init_(CPU *c)
{
    w64_log("[steam] SteamInternal_SteamAPI_Init -> %s", steam_fake() ? "ok (fake)" : "no client");
    RET(steam_fake() ? 0 : 2);
}
static void SteamAPI_GetHSteamUser_(CPU *c) { RET(1); }
static void SteamAPI_RunCallbacks_(CPU *c) { RETV(); }
static void SteamAPI_Shutdown_(CPU *c) { RETV(); }
static void SteamAPI_RegisterCallback_(CPU *c) { RETV(); }
static void SteamAPI_UnregisterCallback_(CPU *c) { RETV(); }
static void SteamAPI_RegisterCallResult_(CPU *c) { RETV(); }
static void SteamAPI_UnregisterCallResult_(CPU *c) { RETV(); }
static void SteamGameServer_RunCallbacks_(CPU *c) { RETV(); }
static void SteamGameServer_GetHSteamUser_(CPU *c) { RET(0); }
static void SteamGameServer_Shutdown_(CPU *c) { RETV(); }
static void SteamGameServer_GetSteamID_(CPU *c) { RET(0); }
static void SteamInternal_GameServer_Init_V2_(CPU *c) { RET(2); }

static void SteamInternal_ContextInit_(CPU *c)
{
    uint64_t d = A(0);
    if (rd64(d + 8) != 1) {
        wr64(d + 8, 1);
        w64_call(c, rd64(d), 1, d + 16);
    }
    RET(d + 16);
}

#define NMETH 160
typedef struct { char ver[64]; uint64_t vtbl[NMETH]; uint64_t self_vptr; } iface_t;
static iface_t *g_if[64];
static int g_nif;
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;
static uint64_t g_seen[1024];
static int g_nseen;

static void make_iface(CPU *c, const char *ver);

static void method(CPU *c)
{
    const char *n = w64_current_hostfn();
    uint64_t key = (uint64_t)(uintptr_t)n;
    int dup = 0;
    pthread_mutex_lock(&g_mu);
    for (int i = 0; i < g_nseen; i++) if (g_seen[i] == key) { dup = 1; break; }
    if (!dup && g_nseen < 1024) g_seen[g_nseen++] = key;
    pthread_mutex_unlock(&g_mu);
    const char *h = strchr(n, '#');
    int k = h ? atoi(h + 1) : -1;
    size_t pl = h ? (size_t)(h - n) : strlen(n);
    char ifn[64];
    snprintf(ifn, sizeof ifn, "%.*s", (int)pl, n);
    const uint64_t steamid = 0x0110000100000001ull;
    uint64_t r = 0;
    int sret = 0;
    if (!strncmp(ifn, "SteamClient", 11)) {
        if (k == 0 || k == 1 || k == 2 || k == 3) { RET(1); } /* CreateSteamPipe / BRelease / ConnectToGlobalUser */
        if (k == 9) { make_iface(c, A(2) ? AS(2) : "SteamUtils009"); return; }
        if (k == 5 || k == 6 || k == 8 || (k >= 10 && k <= 18) || (k >= 22 && k <= 29) || k == 33 || k == 34) {
            const char *ver = A(3) ? AS(3) : NULL;
            make_iface(c, (ver && *ver) ? ver : "SteamGeneric");
            return;
        }
    } else if (!strncmp(ifn, "SteamUser", 9)) {
        if (k == 0 || k == 1) r = 1;
        else if (k == 2) sret = 1;
        else if (k == 18) r = 0;
        else if (k == 23 || k == 24) r = 1;
    } else if (!strncmp(ifn, "SteamFriends", 12)) {
        if (k == 0) r = (uintptr_t)"Player";
        else if (k == 2) r = 1;
    } else if (!strncmp(ifn, "SteamUtils", 10)) {
        if (k == 2) r = 1;
        else if (k == 3) r = (uint64_t)time(NULL);
        else if (k == 4) r = (uintptr_t)"US";
        else if (k == 7) r = 255;
        else if (k == 8) r = app_id();
        else if (k == 21) r = (uintptr_t)"english";
    } else if (!strncmp(ifn, "STEAMAPPS_INTERFACE_VERSION", 27) || !strncmp(ifn, "SteamApps", 9)) {
        if (k == 0 || k == 6 || k == 7) r = 1;                /* BIsSubscribed, BIsSubscribedApp, BIsDlcInstalled */
        else if (k == 4) r = (uintptr_t)"english";
        else if (k == 5) r = (uintptr_t)"english";
        else if (k == 15) r = 0;
        else if (k == 19) r = 1;
        else if (k == 20) sret = 1;
    }
    if (sret) { wr64(c->rdx, steamid); r = c->rdx; }
    if (!dup) w64_log("[steam] %s -> %#llx%s", n, (unsigned long long)r, sret ? " (CSteamID)" : "");
    RET(r);
}

static void make_iface(CPU *c, const char *ver)
{
    if (!steam_fake()) RET(0);
    pthread_mutex_lock(&g_mu);
    for (int i = 0; i < g_nif; i++) if (!strcmp(g_if[i]->ver, ver)) { pthread_mutex_unlock(&g_mu); RET((uintptr_t)&g_if[i]->self_vptr); }
    iface_t *f = calloc(1, sizeof *f);
    snprintf(f->ver, sizeof f->ver, "%s", ver);
    for (int k = 0; k < NMETH; k++) {
        char *nm = malloc(96);
        snprintf(nm, 96, "%s#%d", ver, k);
        f->vtbl[k] = w64_hostfn(nm, method);
    }
    f->self_vptr = (uint64_t)(uintptr_t)f->vtbl;
    if (g_nif < 64) g_if[g_nif++] = f;
    pthread_mutex_unlock(&g_mu);
    w64_log("[steam] interface %s -> fake", ver);
    RET((uintptr_t)&f->self_vptr);
}

static void SteamAPI_InitSafe_(CPU *c) { w64_log("[steam] SteamAPI_InitSafe -> %d", steam_fake()); RET(steam_fake() ? 1 : 0); }
static void SteamAPI_Init_(CPU *c) { w64_log("[steam] SteamAPI_Init -> %d", steam_fake()); RET(steam_fake() ? 1 : 0); }
static void SteamAPI_InitFlat_(CPU *c)
{
    /* SteamAPI_InitFlat(SteamErrMsg *pOutErrMsg) -> ESteamAPIInitResult (0 = OK, 2 = NoSteamClient) */
    if (A(0)) wr8(A(0), 0);
    w64_log("[steam] SteamAPI_InitFlat -> %s", steam_fake() ? "ok (fake)" : "no client");
    RET(steam_fake() ? 0 : 2);
}
static void SteamAPI_IsSteamRunning_(CPU *c) { RET(steam_fake() ? 1 : 0); }
static void SteamAPI_GetHSteamPipe_(CPU *c) { RET(steam_fake() ? 1 : 0); }
static void Steam_GetHSteamUserCurrent_(CPU *c) { RET(steam_fake() ? 1 : 0); }
static void SteamAPI_GetSteamInstallPath_(CPU *c) { RET((uintptr_t)"C:\\Steam"); }
static void SteamAPI_NoOp_(CPU *c) { RETV(); }
static void SteamAPI_Ret0_(CPU *c) { RET(0); }
static void SteamClient_(CPU *c) { make_iface(c, "SteamClient017"); }
static void SteamInternal_CreateInterface_(CPU *c) { make_iface(c, A(0) ? AS(0) : "SteamClient021"); }
static void SteamInternal_FindOrCreateUserInterface_(CPU *c) { make_iface(c, A(1) ? AS(1) : "?"); }
static void SteamInternal_FindOrCreateGameServerInterface_(CPU *c) { RET(0); }

/* ---- flat API ---- */
#define OFFLINE_STEAMID 0x0110000100000001ull             /* names the save folder: My Games/<game>/Steam/<id> */

/* W64_LANG ("es", "pt-BR", "zh-TW"...) in the names the Pixel Remasters compare with, which are not
 * always Steam's own. They only pick the language of the first start; the game has its own setting. */
static const char *game_language(void)
{
    static const struct { const char *code, *name; } t[] = {
        { "ja", "japanese" }, { "fr", "french" }, { "it", "italian" }, { "de", "german" }, { "es", "spanish-latin america" },
        { "ko", "Korean" }, { "zh-TW", "chinese (traditional)" }, { "zh-HK", "chinese (traditional)" }, { "zh", "chinese (simplified)" },
        { "pt", "portuguese" }, { "ru", "russian" }, { "th", "thai" } };
    const char *l = getenv("W64_LANG");
    if (l && strstr(l, "Hant")) return "chinese (traditional)";     /* zh-Hant-TW */
    for (size_t i = 0; l && i < sizeof t / sizeof *t; i++) if (!strncasecmp(l, t[i].code, strlen(t[i].code))) return t[i].name;
    return "english";
}
static const struct { const char *name; uint64_t r; } flat_const[] = {
    { "ISteamApps_BIsSubscribed", 1 }, { "ISteamApps_BIsSubscribedApp", 1 }, { "ISteamApps_BIsAppInstalled", 1 },
    { "ISteamUser_GetHSteamUser", 1 }, { "ISteamUser_GetSteamID", OFFLINE_STEAMID }, { "ISteamApps_GetAppOwner", OFFLINE_STEAMID },
    { "ISteamController_Init", 1 }, { "ISteamController_Shutdown", 1 }, { "ISteamInput_Init", 1 }, { "ISteamInput_Shutdown", 1 },
    { "ISteamUserStats_RequestCurrentStats", 1 }, { "ISteamUserStats_ClearAchievement", 1 },
    { "ISteamUserStats_StoreStats", 1 }, { "ISteamUserStats_ResetAllStats", 1 }, { "ISteamUserStats_IndicateAchievementProgress", 1 },
    { "ISteamUtils_GetConnectedUniverse", 1 }, { "ISteamUtils_GetCurrentBatteryPower", 255 }, { 0 } };
static void flat(CPU *c)
{
    const char *n = w64_current_hostfn();
    const char *s = n + 9;                                /* after "SteamAPI_" */
    uint64_t r = 0;
    static _Alignas(16) uint64_t object[32];              /* what GetISteam... returns; only passed back to us */
    if (strstr(s, "_GetISteam")) r = (uint64_t)(uintptr_t)object;
    else if (!strcmp(s, "ISteamApps_GetCurrentGameLanguage") || !strcmp(s, "ISteamApps_GetAvailableGameLanguages")) r = (uint64_t)(uintptr_t)game_language();
    else if (!strcmp(s, "ISteamUtils_GetSteamUILanguage")) r = (uint64_t)(uintptr_t)"english";
    else if (!strcmp(s, "ISteamUtils_GetAppID")) r = app_id();
    else if (!strcmp(s, "ISteamUtils_GetServerRealTime")) r = (uint64_t)time(NULL);
    else if (!strcmp(s, "ISteamUtils_GetIPCountry")) r = (uint64_t)(uintptr_t)"US";
    else if (!strcmp(s, "ISteamFriends_GetPersonaName")) r = (uint64_t)(uintptr_t)"Player";
    /* (the whole numbers; the games never use the ones for float, GetStat0 and SetStat0) */
    else if (!strcmp(s, "ISteamUserStats_GetStat")) { int v = 0; r = (uint64_t)w64_stat_get(AS(1), &v); if (A(2)) wr32(A(2), (uint32_t)v); }
    else if (!strcmp(s, "ISteamUserStats_SetStat")) { w64_stat_set(AS(1), (int)AU(2)); r = 1; }
    else if (!strcmp(s, "ISteamUserStats_GetAchievement")) { if (A(2)) wr8(A(2), (uint8_t)w64_achievement_get(AS(1))); r = 1; }
    else if (!strcmp(s, "ISteamUserStats_SetAchievement")) { w64_achievement_set(AS(1)); r = 1; }
    else for (int i = 0; flat_const[i].name; i++) if (!strcmp(s, flat_const[i].name)) { r = flat_const[i].r; break; }
    if (w64_trace) w64_log("[steam] %s -> %#llx", s, (unsigned long long)r);
    RET(r);
}
/* GetProcAddress for a flat API name: 0 when it is not one. */
uint64_t w64_steam_flat(const char *name)
{
    static struct { char *name; uint64_t va; } seen[1024];
    static int n;
    if (strncmp(name, "SteamAPI_ISteam", 15) || !steam_fake()) return 0;
    pthread_mutex_lock(&g_mu);
    uint64_t va = 0;
    for (int i = 0; i < n && !va; i++) if (!strcmp(seen[i].name, name)) va = seen[i].va;
    if (!va && n < 1024) { seen[n].name = strdup(name); va = seen[n].va = w64_hostfn(seen[n].name, flat); n++; }
    pthread_mutex_unlock(&g_mu);
    return va;
}

static const w64_export_t steam_exports[] = {
    { "steam_api64.dll", "SteamAPI_RestartAppIfNecessary", SteamAPI_RestartAppIfNecessary_ },
    { "steam_api64.dll", "SteamInternal_SteamAPI_Init", SteamInternal_SteamAPI_Init_ },
    { "steam_api64.dll", "SteamAPI_InitFlat", SteamAPI_InitFlat_ },
    { "steam_api64.dll", "SteamAPI_Init", SteamAPI_Init_ },
    { "steam_api64.dll", "SteamAPI_InitSafe", SteamAPI_InitSafe_ },
    { "steam_api64.dll", "SteamAPI_ManualDispatch_Init", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_ManualDispatch_RunFrame", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_ManualDispatch_GetNextCallback", SteamAPI_Ret0_ },
    { "steam_api64.dll", "SteamAPI_ManualDispatch_FreeLastCallback", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_ManualDispatch_GetAPICallResult", SteamAPI_Ret0_ },
    { "steam_api64.dll", "SteamAPI_ReleaseCurrentThreadMemory", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_IsSteamRunning", SteamAPI_IsSteamRunning_ },
    { "steam_api64.dll", "SteamAPI_GetHSteamUser", SteamAPI_GetHSteamUser_ },
    { "steam_api64.dll", "SteamAPI_GetHSteamPipe", SteamAPI_GetHSteamPipe_ },
    { "steam_api64.dll", "Steam_GetHSteamUserCurrent", Steam_GetHSteamUserCurrent_ },
    { "steam_api64.dll", "SteamAPI_GetSteamInstallPath", SteamAPI_GetSteamInstallPath_ },
    { "steam_api64.dll", "SteamClient", SteamClient_ },
    { "steam_api64.dll", "SteamAPI_RunCallbacks", SteamAPI_RunCallbacks_ },
    { "steam_api64.dll", "Steam_RunCallbacks", SteamAPI_RunCallbacks_ },
    { "steam_api64.dll", "Steam_RegisterInterfaceFuncs", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_SetBreakpadAppID", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_SetMiniDumpComment", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_SetTryCatchCallbacks", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_UseBreakpadCrashHandler", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_WriteMiniDump", SteamAPI_NoOp_ },
    { "steam_api64.dll", "SteamAPI_Shutdown", SteamAPI_Shutdown_ },
    { "steam_api64.dll", "SteamAPI_RegisterCallback", SteamAPI_RegisterCallback_ },
    { "steam_api64.dll", "SteamAPI_UnregisterCallback", SteamAPI_UnregisterCallback_ },
    { "steam_api64.dll", "SteamAPI_RegisterCallResult", SteamAPI_RegisterCallResult_ },
    { "steam_api64.dll", "SteamAPI_UnregisterCallResult", SteamAPI_UnregisterCallResult_ },
    { "steam_api64.dll", "SteamInternal_ContextInit", SteamInternal_ContextInit_ },
    { "steam_api64.dll", "SteamInternal_CreateInterface", SteamInternal_CreateInterface_ },
    { "steam_api64.dll", "SteamInternal_FindOrCreateUserInterface", SteamInternal_FindOrCreateUserInterface_ },
    { "steam_api64.dll", "SteamInternal_FindOrCreateGameServerInterface", SteamInternal_FindOrCreateGameServerInterface_ },
    { "steam_api64.dll", "SteamGameServer_RunCallbacks", SteamGameServer_RunCallbacks_ },
    { "steam_api64.dll", "SteamGameServer_GetHSteamUser", SteamGameServer_GetHSteamUser_ },
    { "steam_api64.dll", "SteamGameServer_GetHSteamPipe", SteamAPI_Ret0_ },
    { "steam_api64.dll", "SteamGameServer_BSecure", SteamAPI_Ret0_ },
    { "steam_api64.dll", "SteamGameServer_InitSafe", SteamAPI_Ret0_ },
    { "steam_api64.dll", "SteamGameServer_Shutdown", SteamGameServer_Shutdown_ },
    { "steam_api64.dll", "SteamGameServer_GetSteamID", SteamGameServer_GetSteamID_ },
    { "steam_api64.dll", "SteamInternal_GameServer_Init_V2", SteamInternal_GameServer_Init_V2_ },
    { 0 }
};
__attribute__((constructor(102))) static void steam_init(void) { w64_register(steam_exports); }
