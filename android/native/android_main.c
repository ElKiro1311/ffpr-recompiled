/*
 * android_main.c - SDL3 entry on Android. SDLActivity calls SDL_main on its SDLThread with the
 * arguments GameActivity.getArguments() returns: <game dir> <user dir>.
 *
 * The game runs on its own thread (the recompiled code wants a big stack); this thread owns the
 * SDL window: it hands the ANativeWindow to DXVK (gfx/dxvk/hp_wsi.cpp), turns touch and keys into
 * Win32 window messages for the game's window (runtime/src/user32.c) and pauses presentation
 * while the app is in the background.
 *
 * Debug switches come from the system property debug.ffpr.env ("W64_TRACE=1;W64_EH_TRACE=1").
 */
#define _GNU_SOURCE
#include "w64.h"
#include <SDL3/SDL.h>
#include <android/log.h>
#include <android/native_window.h>
#include <pthread.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <unistd.h>

void *hp_wsi_set_window(ANativeWindow *window);
int hp_wsi_has_window(void);
void hp_wsi_set_screen(uint32_t w, uint32_t h);
void hp_wsi_pause(int paused, int wait_ms);
void hp_dxvk_save_pipeline_cache(void) __attribute__((weak));
void ninah_vk_load_driver(void);
const char *ninah_vk_driver_summary(void);
const char *ninah_vk_gpu_summary(void);
void w64_user32_set_screen(int w, int h);
void w64_user32_post_input(uint32_t msg, uint64_t wp, uint64_t lp);
void w64_user32_key_state(int vk, int down);
void w64_user32_mouse_pos(int x, int y);
void w64_user32_raw_mouse(int dx, int dy, uint16_t buttons, int16_t wheel);
void w64_user32_key(int vk, int down);
void w64_user32_hold_frames(int n);
unsigned long hp_present_count(void);
void w64_xinput_set(int idx, int connected, uint16_t buttons, uint8_t lt, uint8_t rt,
                    int16_t lx, int16_t ly, int16_t rx, int16_t ry);

static void leave(int code)
{
    w64_log("[android] exit %d", code);
    _exit(code);
}

/* The game ends by itself (ExitProcess, or something failed). Before its first image the list says why (failure.c). */
void w64_shutdown(int code)
{
    w64_failure_closed();
    leave(code);
}

void *w64_read_asset(const char *name, size_t *size)
{
    void *p = SDL_LoadFile(name, size), *r = p ? malloc(*size) : NULL;
    if (r) memcpy(r, p, *size);
    SDL_free(p);
    return r;
}

static void env_from_property(void)
{
    char v[PROP_VALUE_MAX] = "";
    __system_property_get("debug.ffpr.env", v);
    if (!v[0]) return;
    char *save = NULL;
    for (char *t = strtok_r(v, ";", &save); t; t = strtok_r(NULL, ";", &save)) {
        char *eq = strchr(t, '=');
        if (!eq) continue;
        *eq = 0;
        setenv(t, eq + 1, 1);
        __android_log_print(ANDROID_LOG_INFO, "ffpr", "env %s=%s", t, eq + 1);
    }
}

/* <user dir>/debug.env: one NAME=value per line, for switches too long for the property. */
static void env_from_file(void)
{
    char p[1200], l[2048];
    snprintf(p, sizeof p, "%s/debug.env", w64_userdir);
    FILE *f = fopen(p, "r");
    if (!f) return;
    while (fgets(l, sizeof l, f)) {
        l[strcspn(l, "\r\n")] = 0;
        char *eq = strchr(l, '=');
        if (!eq) continue;
        *eq = 0;
        setenv(l, eq + 1, 1);
        __android_log_print(ANDROID_LOG_INFO, "ffpr", "env %s=%s", l, eq + 1);
    }
    fclose(f);
}

static int g_rc = -1;
static void *game_thread(void *arg)
{
    (void)arg;
    if (w64_load(w64_gamedir)) { w64_log("[android] cannot load the game from %s", w64_gamedir); g_rc = 2; return NULL; }
    g_rc = w64_run_entry();
    w64_log("[android] game returned %d", g_rc);
    w64_shutdown(g_rc);
    return NULL;
}

static SDL_Window *g_win;

static void attach_surface(void)
{
    ANativeWindow *nw = SDL_GetPointerProperty(SDL_GetWindowProperties(g_win), SDL_PROP_WINDOW_ANDROID_WINDOW_POINTER, NULL);
    hp_wsi_set_window(nw);
    w64_log("[android] surface %p", (void *)nw);
}

#define WM_ACTIVATEAPP 0x001C

/* Android lifecycle events MUST be handled synchronously in an event watch before
 * surfaceDestroyed returns; waiting for SDL_WaitEventTimeout races with surface teardown. */
static bool SDLCALL app_lifecycle_watch(void *userdata, SDL_Event *e)
{
    (void)userdata;
    if (e->type == SDL_EVENT_WILL_ENTER_BACKGROUND) {
        w64_failure_away(1);
        w64_user32_post_input(WM_ACTIVATEAPP, 0, 0);
        hp_wsi_pause(1, 2000);
        hp_wsi_set_window(NULL);
        if (hp_dxvk_save_pipeline_cache) hp_dxvk_save_pipeline_cache();
        w64_log("[android] paused (surface detached)");
    } else if (e->type == SDL_EVENT_DID_ENTER_FOREGROUND) {
        w64_failure_away(0);
        attach_surface();
        hp_wsi_pause(0, 0);
        w64_user32_post_input(WM_ACTIVATEAPP, 1, 0);
    }
    return true;
}

extern void (*w64_open_url)(const char *url);
static void open_url(const char *url) { if (!SDL_OpenURL(url)) w64_log("[android] %s: %s", url, SDL_GetError()); }

/* ---- audio: the WASAPI emulation (runtime/src/wasapi.c) plays through an SDL audio stream ---- */
static SDL_AudioStream *g_astream;
static SDL_Semaphore *g_ataken;
static SDL_AtomicInt g_amissed;
static int g_aframe = 8;
static volatile int g_apiece;
/* (SDL's audio thread, right before it takes a piece: "missing" bytes of it will be silence) */
static void SDLCALL audio_taken(void *u, SDL_AudioStream *s, int missing, int total)
{
    (void)u; (void)s;
    if (missing > 0) SDL_AddAtomicInt(&g_amissed, missing / g_aframe);
    if (total / g_aframe > 0) g_apiece = total / g_aframe;
    if (SDL_GetSemaphoreValue(g_ataken) == 0) SDL_SignalSemaphore(g_ataken);
}
int w64_audio_sink_open(int rate, int channels)
{
    SDL_AudioSpec spec = { SDL_AUDIO_F32, channels, rate }, dev;
    int piece;
    SDL_SetCurrentThreadPriority(SDL_THREAD_PRIORITY_HIGH);             /* (the caller is the thread that feeds it) */
    g_aframe = channels * (int)sizeof(float);
    g_ataken = SDL_CreateSemaphore(0);
    g_astream = SDL_OpenAudioDeviceStream(SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK, &spec, NULL, NULL);
    if (!g_astream) { w64_log("[android] audio: %s", SDL_GetError()); return -1; }
    if (!SDL_GetAudioDeviceFormat(SDL_GetAudioStreamDevice(g_astream), &dev, &piece)) { dev = spec; piece = 1024; }
    w64_log("[android] audio device: %d Hz, %d channels, %d frames at a time", dev.freq, dev.channels, piece);
    g_apiece = dev.freq > 0 ? (int)((int64_t)piece * rate / dev.freq) : piece;
    SDL_SetAudioStreamGetCallback(g_astream, audio_taken, NULL);
    SDL_ResumeAudioStreamDevice(g_astream);
    return 0;
}
void w64_audio_sink_write(const float *frames, int n) { if (g_astream) SDL_PutAudioStreamData(g_astream, frames, n * g_aframe); }
int w64_audio_sink_queued(void) { return g_astream ? SDL_GetAudioStreamQueued(g_astream) / g_aframe : 0; }
int w64_audio_sink_piece(void) { return g_apiece; }
int w64_audio_sink_missed(void) { return SDL_SetAtomicInt(&g_amissed, 0); }
void w64_audio_sink_wait(int ms) { if (g_ataken) SDL_WaitSemaphoreTimeout(g_ataken, ms); }

/* ---- every SDL gamepad and the on-screen pad count as one: XInput pad 0 ----
 * (a console with its own controls keeps them when the player connects another pad: both work) */
typedef struct { uint16_t buttons; uint8_t lt, rt; int16_t lx, ly, rx, ry; } pad_state_t;
#define PADS 8
static struct { SDL_Gamepad *g; SDL_JoystickID id; pad_state_t s; } g_hw[PADS];
static pad_state_t g_vpad;
static pthread_mutex_t g_pad_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_pad_mute;
static int16_t farther(int16_t a, int16_t b) { return abs(a) >= abs(b) ? a : b; }
static void pad_publish(void)
{
    pthread_mutex_lock(&g_pad_mu);
    pad_state_t p = g_vpad;
    for (int i = 0; i < PADS; i++) {
        const pad_state_t *h = &g_hw[i].s;
        p.buttons |= h->buttons;
        if (h->lt > p.lt) p.lt = h->lt;
        if (h->rt > p.rt) p.rt = h->rt;
        p.lx = farther(p.lx, h->lx); p.ly = farther(p.ly, h->ly);
        p.rx = farther(p.rx, h->rx); p.ry = farther(p.ry, h->ry);
    }
    if (g_pad_mute) memset(&p, 0, sizeof p);
    w64_xinput_set(0, 1, p.buttons, p.lt, p.rt, p.lx, p.ly, p.rx, p.ry);
    pthread_mutex_unlock(&g_pad_mu);
}
static int pad_slot(SDL_JoystickID id)
{
    for (int i = 0; i < PADS; i++) if (g_hw[i].g && g_hw[i].id == id) return i;
    return -1;
}
static uint16_t xbutton(int b)
{
    switch (b) {
    case SDL_GAMEPAD_BUTTON_SOUTH: return 0x1000; case SDL_GAMEPAD_BUTTON_EAST: return 0x2000;
    case SDL_GAMEPAD_BUTTON_WEST: return 0x4000; case SDL_GAMEPAD_BUTTON_NORTH: return 0x8000;
    case SDL_GAMEPAD_BUTTON_BACK: return 0x20; case SDL_GAMEPAD_BUTTON_START: return 0x10;
    case SDL_GAMEPAD_BUTTON_LEFT_STICK: return 0x40; case SDL_GAMEPAD_BUTTON_RIGHT_STICK: return 0x80;
    case SDL_GAMEPAD_BUTTON_LEFT_SHOULDER: return 0x100; case SDL_GAMEPAD_BUTTON_RIGHT_SHOULDER: return 0x200;
    case SDL_GAMEPAD_BUTTON_DPAD_UP: return 0x1; case SDL_GAMEPAD_BUTTON_DPAD_DOWN: return 0x2;
    case SDL_GAMEPAD_BUTTON_DPAD_LEFT: return 0x4; case SDL_GAMEPAD_BUTTON_DPAD_RIGHT: return 0x8;
    }
    return 0;
}
static int16_t inv(int16_t v) { return v == -32768 ? 32767 : (int16_t)-v; }
static void gamepad_event(const SDL_Event *e)            /* (only the SDL thread writes g_hw) */
{
    int i;
    switch (e->type) {
    case SDL_EVENT_GAMEPAD_ADDED:
        if (pad_slot(e->gdevice.which) >= 0) return;
        for (i = 0; i < PADS && g_hw[i].g; i++) {}
        if (i == PADS) return;
        g_hw[i].id = e->gdevice.which;
        g_hw[i].g = SDL_OpenGamepad(e->gdevice.which);
        w64_log("[android] gamepad %d: %s", i, g_hw[i].g ? SDL_GetGamepadName(g_hw[i].g) : "not opened");
        break;
    case SDL_EVENT_GAMEPAD_REMOVED:
        if ((i = pad_slot(e->gdevice.which)) < 0) return;
        SDL_CloseGamepad(g_hw[i].g);
        pthread_mutex_lock(&g_pad_mu);
        memset(&g_hw[i], 0, sizeof g_hw[i]);
        pthread_mutex_unlock(&g_pad_mu);
        w64_log("[android] gamepad %d gone", i);
        break;
    case SDL_EVENT_GAMEPAD_BUTTON_DOWN: case SDL_EVENT_GAMEPAD_BUTTON_UP: {
        if ((i = pad_slot(e->gbutton.which)) < 0) return;
        uint16_t m = xbutton(e->gbutton.button);
        if (e->gbutton.down) g_hw[i].s.buttons |= m; else g_hw[i].s.buttons &= (uint16_t)~m;
        break;
    }
    case SDL_EVENT_GAMEPAD_AXIS_MOTION: {
        if ((i = pad_slot(e->gaxis.which)) < 0) return;
        pad_state_t *p = &g_hw[i].s;
        int16_t v = e->gaxis.value;
        switch (e->gaxis.axis) {
        case SDL_GAMEPAD_AXIS_LEFTX: p->lx = v; break;
        case SDL_GAMEPAD_AXIS_LEFTY: p->ly = inv(v); break;
        case SDL_GAMEPAD_AXIS_RIGHTX: p->rx = v; break;
        case SDL_GAMEPAD_AXIS_RIGHTY: p->ry = inv(v); break;
        case SDL_GAMEPAD_AXIS_LEFT_TRIGGER: p->lt = (uint8_t)(v > 0 ? v >> 7 : 0); break;
        case SDL_GAMEPAD_AXIS_RIGHT_TRIGGER: p->rt = (uint8_t)(v > 0 ? v >> 7 : 0); break;
        }
        break;
    }
    default: return;
    }
    pad_publish();
}

/* ---- the on-screen pad (PadView.java) ---- */
#include <jni.h>
void w64_user32_click(int x, int y);
JNIEXPORT void JNICALL Java_org_ffpr_android_GameActivity_nativeSetPad(JNIEnv *env, jclass cls, jint buttons, jint lt, jint rt,
                                                                            jint lx, jint ly, jint rx, jint ry)
{
    (void)env; (void)cls;
    pthread_mutex_lock(&g_pad_mu);
    g_vpad.buttons = (uint16_t)buttons; g_vpad.lt = (uint8_t)lt; g_vpad.rt = (uint8_t)rt;
    g_vpad.lx = (int16_t)lx; g_vpad.ly = (int16_t)ly; g_vpad.rx = (int16_t)rx; g_vpad.ry = (int16_t)ry;
    pthread_mutex_unlock(&g_pad_mu);
    pad_publish();
}
static int g_sw, g_sh;
static void *tap_thread(void *arg)
{
    intptr_t v = (intptr_t)arg;
    w64_user32_click((int)(v >> 16), (int)(v & 0xFFFF));
    return NULL;
}
JNIEXPORT void JNICALL Java_org_ffpr_android_GameActivity_nativeTap(JNIEnv *env, jclass cls, jfloat x, jfloat y)
{
    (void)env; (void)cls;
    pthread_t th;
    intptr_t v = ((intptr_t)(x * g_sw) << 16) | ((intptr_t)(y * g_sh) & 0xFFFF);
    if (pthread_create(&th, NULL, tap_thread, (void *)v) == 0) pthread_detach(th);
}

/* ---- the panel of the second screen (Deck.java; runtime/src/deck.c, guide.c, sound.c) ---- */
#include <android/bitmap.h>
void w64_deck_want(int want);
void w64_deck_do(const char *what);
size_t w64_deck_json(int which, unsigned *seq, char *to, size_t cap);
int w64_deck_picture(int id, int w, int h, uint16_t *to, size_t stride);
void w64_guide_want(int want);
void w64_guide_areas(const char *areas);
size_t w64_guide_json(unsigned *seq, char *to, size_t cap);
void w64_sound_ask(void);
JNIEXPORT void JNICALL Java_org_ffpr_android_Deck_nativeWant(JNIEnv *env, jclass cls, jint want) { (void)env; (void)cls; w64_deck_want(want); w64_guide_want(want & 4); }
JNIEXPORT void JNICALL Java_org_ffpr_android_Deck_nativeAreas(JNIEnv *env, jclass cls, jstring areas)
{
    (void)cls;
    const char *s = (*env)->GetStringUTFChars(env, areas, NULL);
    if (s) { w64_guide_areas(s); (*env)->ReleaseStringUTFChars(env, areas, s); }
}
JNIEXPORT void JNICALL Java_org_ffpr_android_Deck_nativeDo(JNIEnv *env, jclass cls, jstring order)
{
    (void)cls;
    const char *s = (*env)->GetStringUTFChars(env, order, NULL);
    if (s) { if (!strcmp(s, "sound")) w64_sound_ask(); else w64_deck_do(s); (*env)->ReleaseStringUTFChars(env, order, s); }
}
JNIEXPORT jbyteArray JNICALL Java_org_ffpr_android_Deck_nativeRead(JNIEnv *env, jclass cls, jint which, jboolean again)
{
    static unsigned seq[3]; static char b[160 << 10];       /* (one reader at a time) */
    (void)cls;
    if (again) seq[which] = ~0u;
    size_t n = which == 2 ? w64_guide_json(&seq[2], b, sizeof b) : w64_deck_json(which, &seq[which], b, sizeof b);
    jbyteArray a = n ? (*env)->NewByteArray(env, (jsize)n) : NULL;
    if (a) (*env)->SetByteArrayRegion(env, a, 0, (jsize)n, (const jbyte *)b);
    return a;
}
JNIEXPORT jboolean JNICALL Java_org_ffpr_android_Deck_nativePicture(JNIEnv *env, jclass cls, jint id, jobject to)
{
    (void)cls;
    AndroidBitmapInfo i;
    void *px;
    if (AndroidBitmap_getInfo(env, to, &i) || i.format != ANDROID_BITMAP_FORMAT_RGB_565 || AndroidBitmap_lockPixels(env, to, &px)) return JNI_FALSE;
    int ok = w64_deck_picture(id, (int)i.width, (int)i.height, px, i.stride);
    AndroidBitmap_unlockPixels(env, to);
    return ok != 0;
}

/* ---- text fields: the game opens or closes one (runtime/src/ime.c), GameActivity shows the keyboard ---- */
extern void (*w64_text_input)(int on);
void w64_text_enter(const uint16_t *s, int n);
static uint32_t g_text_event;
static void text_input(int on)                      /* (a thread of the game: the SDL thread calls Java) */
{
    SDL_Event e = { .user = { .type = g_text_event, .code = on } };
    SDL_PushEvent(&e);
}
static void text_input_java(int on)
{
    JNIEnv *env = SDL_GetAndroidJNIEnv();
    jobject act = SDL_GetAndroidActivity();
    if (!env || !act) return;
    jclass cls = (*env)->GetObjectClass(env, act);
    jmethodID m = (*env)->GetMethodID(env, cls, "textInput", "(Z)V");
    if (m) (*env)->CallVoidMethod(env, act, m, (jboolean)(on != 0));
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, cls);
    (*env)->DeleteLocalRef(env, act);
}
/* The game has failed. One opened by a shortcut or a front end has no list under it to go back to: GameActivity brings it.
 * Called on whichever thread ends the game, usually one of the game's own: SDL_GetAndroidJNIEnv attaches it to Java. */
static void game_failed(void)
{
    JNIEnv *env = SDL_GetAndroidJNIEnv();
    jobject act = SDL_GetAndroidActivity();
    if (!env || !act) return;
    jclass cls = (*env)->GetObjectClass(env, act);
    jmethodID m = (*env)->GetMethodID(env, cls, "gameFailed", "()V");
    if (m) (*env)->CallVoidMethod(env, act, m);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, cls);
    (*env)->DeleteLocalRef(env, act);
}
/* ---- an achievement: GameActivity says so (runtime/src/achievements.c) ---- */
static uint32_t g_earned_event;
static void achievement_earned(const char *name, int goal, int count)      /* (a thread of the game, as above) */
{
    SDL_Event e = { .user = { .type = g_earned_event, .code = count, .data1 = strdup(name), .data2 = (void *)(intptr_t)goal } };
    if (!SDL_PushEvent(&e)) free(e.user.data1);
}
static void achievement_earned_java(char *name, int goal, int count)
{
    JNIEnv *env = SDL_GetAndroidJNIEnv();
    jobject act = SDL_GetAndroidActivity();
    if (env && act && name) {
        jclass cls = (*env)->GetObjectClass(env, act);
        jmethodID m = (*env)->GetMethodID(env, cls, "achievementEarned", "(Ljava/lang/String;II)V");
        jstring s = (*env)->NewStringUTF(env, name);
        if (m && s) (*env)->CallVoidMethod(env, act, m, s, (jint)goal, (jint)count);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        (*env)->DeleteLocalRef(env, s);
        (*env)->DeleteLocalRef(env, cls);
    }
    if (env && act) (*env)->DeleteLocalRef(env, act);
    free(name);
}
typedef struct { int n; uint16_t s[]; } text_t;
static void *text_thread(void *arg)
{
    text_t *t = arg;
    w64_text_enter(t->s, t->n);
    free(t);
    return NULL;
}
JNIEXPORT void JNICALL Java_org_ffpr_android_GameActivity_nativeText(JNIEnv *env, jclass cls, jstring s)
{
    (void)cls;
    jsize n = (*env)->GetStringLength(env, s);
    text_t *t = malloc(sizeof *t + (size_t)n * 2 + 2);
    t->n = n;
    (*env)->GetStringRegion(env, s, 0, n, t->s);
    pthread_t th;
    if (pthread_create(&th, NULL, text_thread, t) == 0) pthread_detach(th); else free(t);
}
JNIEXPORT void JNICALL Java_org_ffpr_android_GameActivity_nativeMutePad(JNIEnv *env, jclass cls, jboolean mute)
{
    (void)env; (void)cls;
    g_pad_mute = mute;
    pad_publish();
}

/* ---- touch -> mouse ---- */
#define WM_MOUSEMOVE   0x0200
#define WM_LBUTTONDOWN 0x0201
#define WM_LBUTTONUP   0x0202
#define WM_KEYDOWN     0x0100
#define WM_KEYUP       0x0101
#define WM_CHAR        0x0102
static SDL_FingerID g_finger;
static int g_finger_down, g_lx, g_ly;
static unsigned long g_down_frame;
static uint64_t mlp(int x, int y) { return (uint64_t)(uint16_t)x | ((uint64_t)(uint16_t)y << 16); }
static void touch(const SDL_TouchFingerEvent *f, int kind)
{
    int x = (int)(f->x * g_sw), y = (int)(f->y * g_sh);
    if (kind == SDL_EVENT_FINGER_DOWN) {
        if (g_finger_down) return;
        g_finger = f->fingerID; g_finger_down = 1;
        w64_user32_mouse_pos(x, y);
        w64_user32_post_input(WM_MOUSEMOVE, 0, mlp(x, y));
        w64_user32_raw_mouse(x - g_lx, y - g_ly, 0, 0);
        w64_user32_key_state(1 /* VK_LBUTTON */, 1);
        w64_user32_raw_mouse(0, 0, 0x0001 /* RI_MOUSE_LEFT_BUTTON_DOWN */, 0);
        w64_user32_post_input(WM_LBUTTONDOWN, 1, mlp(x, y));
        g_down_frame = hp_present_count();
    } else if (f->fingerID == g_finger && g_finger_down) {
        w64_user32_mouse_pos(x, y);
        if (kind == SDL_EVENT_FINGER_MOTION) {
            w64_user32_raw_mouse(x - g_lx, y - g_ly, 0, 0);
            w64_user32_post_input(WM_MOUSEMOVE, 1, mlp(x, y));
        } else {
            g_finger_down = 0;
            if (hp_present_count() < g_down_frame + 2) w64_user32_hold_frames(2);
            w64_user32_key_state(1, 0);
            w64_user32_raw_mouse(0, 0, 0x0002 /* RI_MOUSE_LEFT_BUTTON_UP */, 0);
            w64_user32_post_input(WM_LBUTTONUP, 0, mlp(x, y));
        }
    } else return;
    g_lx = x; g_ly = y;
}

/* SDL scancode (USB HID usage) -> Windows virtual key */
static int hp_input_vk_from_scancode(int sc)
{
    if (sc >= 4 && sc <= 29) return 'A' + (sc - 4);
    if (sc >= 30 && sc <= 38) return '1' + (sc - 30);
    if (sc == 39) return '0';
    if (sc >= 58 && sc <= 69) return 0x70 + (sc - 58);          /* F1-F12 */
    switch (sc) {
    case 40: return 0x0D; case 41: return 0x1B; case 42: return 0x08; case 43: return 0x09; case 44: return 0x20;
    case 45: return 0xBD; case 46: return 0xBB; case 47: return 0xDB; case 48: return 0xDD; case 49: return 0xDC;
    case 51: return 0xBA; case 52: return 0xDE; case 53: return 0xC0; case 54: return 0xBC; case 55: return 0xBE;
    case 56: return 0xBF; case 57: return 0x14;
    case 73: return 0x2D; case 74: return 0x24; case 75: return 0x21; case 76: return 0x2E; case 77: return 0x23;
    case 78: return 0x22; case 79: return 0x27; case 80: return 0x25; case 81: return 0x28; case 82: return 0x26;
    case 224: case 228: return 0x11;                            /* VK_CONTROL */
    case 225: case 229: return 0x10;                            /* VK_SHIFT */
    case 226: case 230: return 0x12;                            /* VK_MENU */
    }
    return 0;
}

static void key(const SDL_KeyboardEvent *k)
{
    int vk = hp_input_vk_from_scancode(k->scancode);
    if (vk) w64_user32_key(vk, k->type == SDL_EVENT_KEY_DOWN);
}

__attribute__((visibility("default"))) int SDL_main(int argc, char *argv[])
{
    env_from_property();
    snprintf(w64_gamedir, sizeof w64_gamedir, "%s", argc > 1 ? argv[1] : "/sdcard/Android/data/org.ffpr.android/files/games");
    snprintf(w64_userdir, sizeof w64_userdir, "%s", argc > 2 ? argv[2] : "/sdcard/Android/data/org.ffpr.android/files/user");
    mkdir(w64_userdir, 0777);
    env_from_file();
    setenv("DXVK_STATE_CACHE_PATH", w64_userdir, 0);
    if (!getenv("DXVK_CONFIG_FILE")) {
        /* Disable 4x MSAA on mobile tiled GPUs (Adreno GMEM tile-spill bottleneck) and relax
         * redundant barriers while keeping full render resolution and crisp visuals. */
        char confp[1200];
        snprintf(confp, sizeof confp, "%s/dxvk.conf", w64_userdir);
        FILE *cf = fopen(confp, "w");
        if (cf) {
            fputs("d3d11.disableMsaa = True\nd3d11.relaxedBarriers = True\n", cf);
            fclose(cf);
            setenv("DXVK_CONFIG_FILE", confp, 0);
        }
    }
    char logp[1200];
    snprintf(logp, sizeof logp, "%s/runtime.log", w64_userdir);
    unlink(logp);
    setenv("W64_LOGFILE", logp, 0);
    if (getenv("W64_TRACE")) w64_trace = atoi(getenv("W64_TRACE"));
    { extern int g_eh_trace; if (getenv("W64_EH_TRACE")) g_eh_trace = 1; }
    if (chdir(w64_gamedir)) {}
    const char *mode = getenv("NINAH_VK_DRIVER");
    w64_failure_show = game_failed;
    w64_failure_start(mode && !strcmp(mode, "custom"));     /* (before the driver: loading one can end the game) */
    ninah_vk_load_driver();
    w64_log("[android] %s | GPU: %s", ninah_vk_driver_summary(), ninah_vk_gpu_summary());
    if (strcmp(ninah_vk_gpu_summary(), "unknown")) w64_failure_gpu_name(ninah_vk_gpu_summary());

    w64_open_url = open_url;
    SDL_SetHint(SDL_HINT_ORIENTATIONS, "LandscapeLeft LandscapeRight");
    if (!SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS | SDL_INIT_AUDIO | SDL_INIT_GAMEPAD)) { w64_log("[android] SDL_Init: %s", SDL_GetError()); w64_shutdown(1); }
    g_win = SDL_CreateWindow("FFPR Recomp", 0, 0, SDL_WINDOW_FULLSCREEN);
    if (!g_win) { w64_log("[android] SDL_CreateWindow: %s", SDL_GetError()); w64_shutdown(1); }
    SDL_GetWindowSizeInPixels(g_win, &g_sw, &g_sh);
    const char *rs = getenv("W64_RENDER_SIZE");
    if (rs) sscanf(rs, "%dx%d", &g_sw, &g_sh);
    if (g_sw < g_sh) { int t = g_sw; g_sw = g_sh; g_sh = t; }
    w64_user32_set_screen(g_sw, g_sh);
    hp_wsi_set_screen((uint32_t)g_sw, (uint32_t)g_sh);
    char scr[32];
    snprintf(scr, sizeof scr, "%dx%d", g_sw, g_sh);
    setenv("W64_SCREEN", scr, 1);
    if (!getenv("W64_ARGS")) {
        static char args[512];
        snprintf(args, sizeof args, "-screen-fullscreen 0 -popupwindow -screen-width %d -screen-height %d "
                 "-logFile C:\\Users\\Player\\player.log", g_sw, g_sh);
        setenv("W64_ARGS", args, 1);
    }
    w64_log("[android] game %s user %s screen %dx%d args %s", w64_gamedir, w64_userdir, g_sw, g_sh, getenv("W64_ARGS"));
    attach_surface();
    SDL_AddEventWatch(app_lifecycle_watch, NULL);
    pad_publish();
    g_text_event = SDL_RegisterEvents(1);
    w64_text_input = text_input;
    g_earned_event = SDL_RegisterEvents(1);
    w64_achievement_earned = achievement_earned;

    pthread_attr_t at;
    pthread_attr_init(&at);
    pthread_attr_setstacksize(&at, 512u << 20);
    pthread_t th;
    if (pthread_create(&th, &at, game_thread, NULL)) { w64_log("[android] pthread_create failed"); w64_shutdown(1); }

    for (;;) {
        SDL_Event e;
        if (!SDL_WaitEventTimeout(&e, 200)) continue;
        switch (e.type) {
        case SDL_EVENT_FINGER_DOWN: case SDL_EVENT_FINGER_MOTION: case SDL_EVENT_FINGER_UP:
            touch(&e.tfinger, e.type);
            break;
        case SDL_EVENT_KEY_DOWN: case SDL_EVENT_KEY_UP:
            key(&e.key);
            break;
        case SDL_EVENT_GAMEPAD_ADDED: case SDL_EVENT_GAMEPAD_REMOVED: case SDL_EVENT_GAMEPAD_BUTTON_DOWN:
        case SDL_EVENT_GAMEPAD_BUTTON_UP: case SDL_EVENT_GAMEPAD_AXIS_MOTION:
            gamepad_event(&e);
            break;
        case SDL_EVENT_WINDOW_RESTORED:
        case SDL_EVENT_WINDOW_SHOWN:
        case SDL_EVENT_WINDOW_EXPOSED:
            if (!hp_wsi_has_window()) {
                attach_surface();
                if (hp_wsi_has_window()) {
                    hp_wsi_pause(0, 0);
                    w64_user32_post_input(WM_ACTIVATEAPP, 1, 0);
                }
            }
            break;
        case SDL_EVENT_TERMINATING:
        case SDL_EVENT_QUIT:            /* the player or Android, not the game: nothing to explain */
            w64_failure_away(1);
            leave(0);
            break;
        default:
            if (e.type == g_text_event) text_input_java(e.user.code);
            else if (e.type == g_earned_event) achievement_earned_java(e.user.data1, (int)(intptr_t)e.user.data2, e.user.code);
            break;
        }
    }
    return 0;
}
