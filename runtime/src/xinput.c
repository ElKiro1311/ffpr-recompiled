/*
 * xinput.c - XInput for the recompiled game: up to four pads whose state the platform layer
 * sets (SDL gamepads and the on-screen pad on Android, android_main.c; nothing on the host).
 * Unity's input system uses XInput when Windows.Gaming.Input is not there.
 */
#include "w64.h"
#include <pthread.h>
#include <stdlib.h>

typedef struct {
    int connected;
    uint32_t packet;
    uint16_t buttons;
    uint8_t lt, rt;
    int16_t lx, ly, rx, ry;
    uint16_t latched, reported;          /* see hold() */
    unsigned long down_frame[16];
} pad_t;
void w64_user32_post_input(uint32_t msg, uint64_t wp, uint64_t lp);
static pad_t g_pads[4];
static pthread_mutex_t g_mu = PTHREAD_MUTEX_INITIALIZER;

/* A touch on a pad button can be shorter than a frame at the game's frame rate; Unity polls XInput
 * once per frame and would miss it. A pressed button is reported for at least two presented frames
 * (the D3D side's frame counter; without one, presses are not held). */
__attribute__((weak)) unsigned long hp_present_count(void) { return 0; }
static uint16_t hold(pad_t *p)
{
    unsigned long now = hp_present_count();
    for (int b = 0; b < 16; b++)
        if ((p->latched >> b & 1) && now >= p->down_frame[b] + 2) p->latched &= (uint16_t)~(1u << b);
    uint16_t r = p->buttons | p->latched;
    if (r != p->reported) { p->reported = r; p->packet++; }
    return r;
}

/* XINPUT_GAMEPAD_* button bits: DPAD_UP 0x1, DOWN 0x2, LEFT 0x4, RIGHT 0x8, START 0x10, BACK 0x20,
 * LEFT_THUMB 0x40, RIGHT_THUMB 0x80, LEFT_SHOULDER 0x100, RIGHT_SHOULDER 0x200, A 0x1000,
 * B 0x2000, X 0x4000, Y 0x8000. Sticks -32768..32767 (up = positive Y), triggers 0..255. */
void w64_xinput_set(int idx, int connected, uint16_t buttons, uint8_t lt, uint8_t rt,
                    int16_t lx, int16_t ly, int16_t rx, int16_t ry)
{
    if (idx < 0 || idx > 3) return;
    pthread_mutex_lock(&g_mu);
    pad_t *p = &g_pads[idx];
    if (p->connected != connected || p->buttons != buttons || p->lt != lt || p->rt != rt ||
        p->lx != lx || p->ly != ly || p->rx != rx || p->ry != ry) {
        p->packet++;
        static int log = -1;
        if (log < 0) log = getenv("W64_INPUT_LOG") != NULL;
        if (log) w64_log("[xinput] pad %d: buttons %04x, triggers %d %d, sticks %d %d, %d %d", idx, buttons, lt, rt, lx, ly, rx, ry);
    }
    uint16_t pressed = (uint16_t)(buttons & ~p->buttons);
    if (pressed && hp_present_count()) {
        unsigned long now = hp_present_count();
        for (int b = 0; b < 16; b++) if (pressed >> b & 1) p->down_frame[b] = now;
        p->latched |= pressed;
    }
    int changed = p->connected != connected;
    p->connected = connected; p->buttons = buttons; p->lt = lt; p->rt = rt;
    p->lx = lx; p->ly = ly; p->rx = rx; p->ry = ry;
    pthread_mutex_unlock(&g_mu);
    /* WM_DEVICECHANGE, DBT_DEVNODES_CHANGED: Unity's old input only looks for XInput pads at start
     * and after this message. */
    if (changed) w64_user32_post_input(0x0219, 7, 0);
}

#define ERROR_DEVICE_NOT_CONNECTED 1167u
#define ERROR_EMPTY_ 4306u

/* XInputGetState(idx, XINPUT_STATE*): packet 0, buttons 4, lt 6, rt 7, lx 8, ly 10, rx 12, ry 14 */
static void XInputGetState_(CPU *c)
{
    uint32_t i = AU(0);
    if (i > 3) RET(ERROR_DEVICE_NOT_CONNECTED);
    pthread_mutex_lock(&g_mu);
    uint16_t buttons = hold(&g_pads[i]);
    pad_t p = g_pads[i];
    pthread_mutex_unlock(&g_mu);
    if (!p.connected) RET(ERROR_DEVICE_NOT_CONNECTED);
    uint64_t s = A(1);
    wr32(s, p.packet); wr16(s + 4, buttons); wr8(s + 6, p.lt); wr8(s + 7, p.rt);
    wr16(s + 8, (uint16_t)p.lx); wr16(s + 10, (uint16_t)p.ly); wr16(s + 12, (uint16_t)p.rx); wr16(s + 14, (uint16_t)p.ry);
    RET(0);
}
static void XInputSetState_(CPU *c) { uint32_t i = AU(0); RET(i <= 3 && g_pads[i].connected ? 0 : ERROR_DEVICE_NOT_CONNECTED); }
/* XINPUT_CAPABILITIES: Type 0, SubType 1, Flags 2, Gamepad 4 (12 bytes), Vibration 16 (4) */
static void XInputGetCapabilities_(CPU *c)
{
    uint32_t i = AU(0);
    if (i > 3 || !g_pads[i].connected) RET(ERROR_DEVICE_NOT_CONNECTED);
    uint64_t s = A(2);
    memset((void *)(uintptr_t)s, 0, 20);
    wr8(s, 1 /* XINPUT_DEVTYPE_GAMEPAD */); wr8(s + 1, 1 /* GAMEPAD */);
    wr16(s + 4, 0xF3FF); wr8(s + 6, 255); wr8(s + 7, 255);
    wr16(s + 8, 0xFFC0); wr16(s + 10, 0xFFC0); wr16(s + 12, 0xFFC0); wr16(s + 14, 0xFFC0);
    wr16(s + 16, 0xFFFF); wr16(s + 18, 0xFFFF);
    RET(0);
}
static void XInputEnable_(CPU *c) { RETV(); }
static void XInputGetKeystroke_(CPU *c) { uint32_t i = AU(0); RET(i <= 3 && g_pads[i].connected ? ERROR_EMPTY_ : ERROR_DEVICE_NOT_CONNECTED); }
/* XINPUT_BATTERY_INFORMATION: type 0 (WIRED 1), level 1 (FULL 3) */
static void XInputGetBatteryInformation_(CPU *c) { uint32_t i = AU(0); if (i > 3 || !g_pads[i].connected) RET(ERROR_DEVICE_NOT_CONNECTED); wr8(A(2), 1); wr8(A(2) + 1, 3); RET(0); }

/* ------------------------------------------------------------------ the same pads as HID devices
 * Unity's old input lists the pads in the raw input device list and takes their names from HID
 * (Input.GetJoystickNames). A path with "IG_" in it marks an XInput pad: the engine then reads its
 * state from XInput and the HID side is only asked what the device looks like. */
#define HID_SUCCESS 0x110000u
#define HID_HANDLE 0x5E1D0000ull                  /* what CreateFileW returns for such a path: | pad index */
#define HID_RAW 0x52490010ull                     /* the raw input device handle: + pad index */
static const char HID_NAME[] = "Controller (XBOX 360 For Windows)";
static const uint8_t g_preparsed[64] __attribute__((aligned(16)));

int w64_pad_connected(int i) { return i >= 0 && i < 4 && g_pads[i].connected; }
int w64_hid_index(uint64_t h) { return (h & ~3ull) == HID_HANDLE ? (int)(h & 3) : -1; }
uint64_t w64_hid_raw(int i) { return HID_RAW + (unsigned)i; }
void w64_hid_path(int i, char *out, size_t cap)
{
    snprintf(out, cap, "\\\\?\\HID#VID_045E&PID_028E&IG_0%d#7&%08x&0&0000#{4d1e55b2-f16f-11cf-88cb-001111000030}", i, 0x1f3a5c70u + (unsigned)i);
}
/* CreateFileW on one of those paths; 0: not a HID path, or no such pad */
uint64_t w64_hid_open(const char *path)
{
    const char *g = strstr(path, "&IG_0");
    if (strncmp(path, "\\\\?\\HID#", 8) || !g || g[5] < '0' || g[5] > '3' || !w64_pad_connected(g[5] - '0')) return 0;
    return HID_HANDLE | (unsigned)(g[5] - '0');
}
static void HidD_GetPreparsedData_(CPU *c) { if (w64_hid_index(A(0)) < 0) RET(0); wr64(A(1), (uintptr_t)g_preparsed); RET(1); }
static void HidD_FreePreparsedData_(CPU *c) { RET(1); }
static void HidD_GetProductString_(CPU *c)
{
    if (w64_hid_index(A(0)) < 0 || AU(2) < sizeof HID_NAME * 2) RET(0);
    utf8_to_w16(HID_NAME, (uint16_t *)AP(1), (int)sizeof HID_NAME);
    RET(1);
}
static void hid_no_string(CPU *c) { RET(0); }
static void HidD_GetAttributes_(CPU *c)
{
    if (w64_hid_index(A(0)) < 0) RET(0);
    wr32(A(1), 12); wr16(A(1) + 4, 0x045E); wr16(A(1) + 6, 0x028E); wr16(A(1) + 8, 0x0114);
    RET(1);
}
/* The report of an Xbox pad: five 16-bit axes (data 0-4), ten buttons (5-14) and a hat (15). */
static void HidP_GetCaps_(CPU *c)
{
    uint64_t p = A(1);
    memset(AP(1), 0, 64);
    wr16(p, 5); wr16(p + 2, 1);                                    /* game pad, generic desktop */
    wr16(p + 4, 15);                                               /* input report bytes */
    wr16(p + 0x2C, 4); wr16(p + 0x2E, 1); wr16(p + 0x30, 6); wr16(p + 0x32, 16);
    RET(HID_SUCCESS);
}
static void hid_cap(uint64_t p, uint16_t page, uint16_t u0, uint16_t u1, uint16_t d0)
{
    memset((void *)(uintptr_t)p, 0, 72);
    wr16(p, page); wr16(p + 4, 2); wr16(p + 8, 5); wr16(p + 10, 1);
    wr8(p + 12, u0 != u1); wr8(p + 15, 1);                         /* IsRange, IsAbsolute */
    wr16(p + 0x38, u0); wr16(p + 0x3A, u1); wr16(p + 0x44, d0); wr16(p + 0x46, (uint16_t)(d0 + u1 - u0));
}
static void HidP_GetButtonCaps_(CPU *c)
{
    if (AU(0) != 0 || rd16(A(2)) < 1) { wr16(A(2), 0); RET(0xC0110007u); } /* HIDP_STATUS_BUFFER_TOO_SMALL */
    hid_cap(A(1), 9, 1, 10, 5);
    wr16(A(2), 1);
    RET(HID_SUCCESS);
}
static void HidP_GetValueCaps_(CPU *c)
{
    static const uint16_t usage[6] = { 0x31, 0x30, 0x34, 0x33, 0x32, 0x39 }; /* Y, X, Ry, Rx, Z, hat */
    if (AU(0) != 0 || rd16(A(2)) < 6) { wr16(A(2), 0); RET(0xC0110007u); }
    for (unsigned i = 0; i < 6; i++) {
        uint64_t p = A(1) + 72 * i;
        hid_cap(p, 1, usage[i], usage[i], (uint16_t)(i < 5 ? i : 15));
        wr8(p + 16, i == 5); wr16(p + 18, i < 5 ? 16 : 4); wr16(p + 20, 1);
        wr32(p + 40, i < 5 ? 0 : 1); wr32(p + 44, i < 5 ? 0xFFFF : 8);           /* logical range */
        wr32(p + 48, 0); wr32(p + 52, i < 5 ? 0xFFFF : 315);                    /* physical range */
    }
    wr16(A(2), 6);
    RET(HID_SUCCESS);
}
static void HidP_MaxDataListLength_(CPU *c) { RET(16); }
static void HidP_GetData_(CPU *c) { if (A(2)) wr32(A(2), 0); RET(HID_SUCCESS); }
static void hidp_not_supported(CPU *c) { RET(0xC0110004u); }       /* HIDP_STATUS_USAGE_NOT_FOUND */

#define XI(dll) \
    { dll, "XInputGetState", XInputGetState_ }, { dll, "XInputSetState", XInputSetState_ }, \
    { dll, "XInputGetCapabilities", XInputGetCapabilities_ }, { dll, "XInputEnable", XInputEnable_ }, \
    { dll, "XInputGetKeystroke", XInputGetKeystroke_ }, { dll, "XInputGetBatteryInformation", XInputGetBatteryInformation_ }, \
    { dll, "#100", XInputGetState_ }        /* XInputGetStateEx (guide button) */
static const w64_export_t xinput_exports[] = {
    XI("xinput1_4.dll"), XI("xinput1_3.dll"), XI("xinput9_1_0.dll"), XI("xinput1_2.dll"), XI("xinput1_1.dll"),
    { "HID.DLL", "HidD_GetPreparsedData", HidD_GetPreparsedData_ }, { "HID.DLL", "HidD_FreePreparsedData", HidD_FreePreparsedData_ },
    { "HID.DLL", "HidD_GetProductString", HidD_GetProductString_ }, { "HID.DLL", "HidD_GetManufacturerString", hid_no_string },
    { "HID.DLL", "HidD_GetSerialNumberString", hid_no_string }, { "HID.DLL", "HidD_GetAttributes", HidD_GetAttributes_ },
    { "HID.DLL", "HidP_GetCaps", HidP_GetCaps_ }, { "HID.DLL", "HidP_GetButtonCaps", HidP_GetButtonCaps_ },
    { "HID.DLL", "HidP_GetValueCaps", HidP_GetValueCaps_ }, { "HID.DLL", "HidP_MaxDataListLength", HidP_MaxDataListLength_ },
    { "HID.DLL", "HidP_GetData", HidP_GetData_ }, { "HID.DLL", "HidP_SetUsages", hidp_not_supported },
    { "HID.DLL", "HidP_SetUsageValue", hidp_not_supported },
    { 0 }
};
__attribute__((constructor(102))) static void xinput_init(void)
{
    if (getenv("W64_PAD")) g_pads[0].connected = 1;                /* a pad from the start (testing) */
    w64_register(xinput_exports);
}
