/*
 * ime.c - IMM32, and the text the player types on the device's own keyboard.
 *
 * Unity gives its window an input context while a text field is active and takes it away afterwards, so that
 * is when the platform layer shows its keyboard and hides it (w64_text_input, android_main.c). There is no
 * composition: the text comes back finished, with w64_text_enter.
 */
#include "w64.h"
#include <stdatomic.h>
#include <stdlib.h>
#include <unistd.h>

void w64_user32_post_input(uint32_t msg, uint64_t wp, uint64_t lp);
void w64_user32_key(int vk, int down);
void w64_user32_hold_frames(int n);

#define CONTEXT 0x1D0001u
static atomic_int g_context = 1;         /* (a new window has one) */
void (*w64_text_input)(int on);

static int associate(int on)
{
    int old = atomic_exchange(&g_context, on);
    if (old != on) {
        w64_log("[ime] text input %s", on ? "on" : "off");
        if (w64_text_input) w64_text_input(on);
    }
    return old;
}
static void ImmGetContext_(CPU *c) { RET(g_context ? CONTEXT : 0); }
static void ImmReleaseContext_(CPU *c) { RET(1); }
static void ImmAssociateContext_(CPU *c) { RET(associate(A(1) != 0) ? CONTEXT : 0); }
static void ImmAssociateContextEx_(CPU *c) { associate(A(1) || (AU(2) & 0x10 /* IACE_DEFAULT */)); RET(1); }
static void ImmNone_(CPU *c) { RET(0); }

/* Types `n` UTF-16 units into the active text field and presses Enter. A field opens with its text selected,
 * so this replaces it; without text, what there was stays. */
void w64_text_enter(const uint16_t *s, int n)
{
    for (int i = 0; i < n; i++)
        if (s[i] >= 0x20) w64_user32_post_input(0x0102 /* WM_CHAR */, s[i], 1);
    w64_user32_hold_frames(3);
    w64_user32_key(0x0D, 1);
    w64_user32_hold_frames(3);
    w64_user32_key(0x0D, 0);
}

static const w64_export_t ime_exports[] = {
    { "IMM32.dll", "ImmGetContext", ImmGetContext_ }, { "IMM32.dll", "ImmReleaseContext", ImmReleaseContext_ },
    { "IMM32.dll", "ImmAssociateContext", ImmAssociateContext_ }, { "IMM32.dll", "ImmAssociateContextEx", ImmAssociateContextEx_ },
    { "IMM32.dll", "ImmGetCompositionStringW", ImmNone_ }, { "IMM32.dll", "ImmGetConversionStatus", ImmNone_ },
    { "IMM32.dll", "ImmNotifyIME", ImmNone_ }, { "IMM32.dll", "ImmSetCompositionStringW", ImmNone_ },
    { 0 }
};
__attribute__((constructor(102))) static void ime_init(void) { w64_register(ime_exports); }
