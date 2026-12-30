/* The sound of a touch on the guide of the second screen, if the player asks for it (DeckView.PREF_TOUCH). The app has no
 * sound of its own: the running game plays the one that its menus have for a choice, through the method that they call.
 * Nothing is asked of the game before the first touch. The six games share every class used here. */
#include "managed.h"

#define SOON 250000000ull                                    /* what was touched longer ago (no image came) is not played late */
static uint64_t g_touched;                                   /* when; 0 = nothing to play */

/* Any thread. */
void w64_sound_ask(void) { __atomic_store_n(&g_touched, w64_now_ns(), __ATOMIC_RELAXED); }

static uint64_t class_named(CPU *c, const char *ns, const char *name)
{
    uint64_t k = class_of(c, "Assembly-CSharp", ns, name);
    return k ? k : class_of(c, "Assembly-CSharp-firstpass", ns, name);
}
/* AudioManager.Instance.PlaySe(SystemSeDefine.ChoiceId, 0, 0, 0). Returns 0 if this game has no such thing. */
static int play(CPU *c)
{
    API(runtime_class_init); API(class_get_field_from_name); API(field_static_get_value);
    uint64_t k = class_named(c, "Last.Management", "AudioManager"), se = class_named(c, "Last.Defaine.Audio", "SystemSeDefine");
    uint64_t instance = method_of(c, k, "get_Instance", 0), m = method_of(c, k, "PlaySe", 4);
    uint64_t f = se ? w64_call(c, f_class_get_field_from_name, 2, se, PTR("ChoiceId")) : 0;
    if (!instance || !m || !f) return 0;
    int id = 0; float none = 0; void *a[4] = { &id, &none, &none, &none };
    w64_call(c, f_runtime_class_init, 1, se);
    w64_call(c, f_field_static_get_value, 2, f, PTR(&id));
    uint64_t audio = invoke(c, instance, 0, NULL, NULL);
    if (audio) invoke(c, m, audio, a, NULL);
    return 1;
}

/* Called each time the main thread looks for messages: once per frame. */
void w64_sound_poll(CPU *c)
{
    static uint64_t main_thread; static int inside, warm, none;
    if (!main_thread) main_thread = w64_thread_id();
    if (w64_thread_id() != main_thread || inside) return;
    if (warm < 300) warm += api("il2cpp_domain_get") != 0;                      /* the engine has started by then */
    if (!__atomic_load_n(&g_touched, __ATOMIC_RELAXED)) return;
    uint64_t at = __atomic_exchange_n(&g_touched, 0, __ATOMIC_RELAXED);
    if (none || warm < 300 || w64_now_ns() - at > SOON) return;
    inside = 1;
    API(gc_disable); API(gc_enable);
    w64_call(c, f_gc_disable, 0);                                               /* the objects that the answers bring are only held from here */
    int state = game_state(c);
    if (state == GS_PLAYER || state == GS_RIDE || state == GS_MENU || state == GS_BATTLE)       /* not while a place opens, a scene plays, somebody talks or in a shop */
        if (!play(c)) { none = 1; w64_log("[sound] this game has no sound for a touch"); }
    w64_call(c, f_gc_enable, 0);
    inside = 0;
}
