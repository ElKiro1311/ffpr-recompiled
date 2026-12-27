/* The managed side of the game (IL2CPP), called by name from the game's own main thread: classes, methods, fields.
 * Everything here needs the translated CPU state of that thread, and no object is kept from one call to the next. */
#ifndef W64_MANAGED_H
#define W64_MANAGED_H
#include "w64.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define MG static __attribute__((unused))
#define PTR(p) ((uint64_t)(uintptr_t)(p))

MG uint64_t api(const char *name)
{
    w64_module_t *m = w64_module_find("GameAssembly.dll");
    return m && m->attached ? w64_module_export(m, name) : 0;
}
#define API(n) static uint64_t f_##n; if (!f_##n) f_##n = api("il2cpp_" #n)

MG uint64_t class_of(CPU *c, const char *assembly, const char *ns, const char *name)
{
    API(domain_get); API(domain_assembly_open); API(assembly_get_image); API(class_from_name);
    uint64_t d = w64_call(c, f_domain_get, 0), a = d ? w64_call(c, f_domain_assembly_open, 2, d, PTR(assembly)) : 0;
    uint64_t i = a ? w64_call(c, f_assembly_get_image, 1, a) : 0;
    return i ? w64_call(c, f_class_from_name, 3, i, PTR(ns), PTR(name)) : 0;
}
MG uint64_t method_of(CPU *c, uint64_t klass, const char *name, int n)
{
    API(class_get_method_from_name);
    return klass ? w64_call(c, f_class_get_method_from_name, 3, klass, PTR(name), (uint64_t)(int64_t)n) : 0;
}
MG uint64_t class_of_object(CPU *c, uint64_t o) { API(object_get_class); return o ? w64_call(c, f_object_get_class, 1, o) : 0; }
MG const char *class_name(CPU *c, uint64_t k) { API(class_get_name); return k ? (const char *)(uintptr_t)w64_call(c, f_class_get_name, 1, k) : ""; }

/* obj.method(args): each argument is the object itself or the address of the value. *failed: no such method, or an exception. */
MG uint64_t invoke(CPU *c, uint64_t method, uint64_t obj, void **args, int *failed)
{
    API(runtime_invoke);
    uint64_t exc = 0;
    if (failed) *failed = 1;
    if (!method) return 0;
    uint64_t r = w64_call(c, f_runtime_invoke, 4, method, obj, PTR(args), PTR(&exc));
    if (exc) {
        w64_log("[managed] exception %s", class_name(c, class_of_object(c, exc)));
        return 0;
    }
    if (failed) *failed = 0;
    return r;
}
MG uint64_t find_object(CPU *c, uint64_t klass)
{
    API(class_get_type); API(type_get_object);
    static uint64_t m;
    if (!m) m = method_of(c, class_of(c, "UnityEngine.CoreModule", "UnityEngine", "Object"), "FindObjectOfType", 1);
    if (!klass) return 0;
    void *args[1] = { (void *)(uintptr_t)w64_call(c, f_type_get_object, 1, w64_call(c, f_class_get_type, 1, klass)) };
    return invoke(c, m, 0, args, NULL);
}
MG uint64_t field(CPU *c, uint64_t obj, const char *name)
{
    API(class_get_field_from_name); API(field_get_offset);
    uint64_t f = obj ? w64_call(c, f_class_get_field_from_name, 2, class_of_object(c, obj), PTR(name)) : 0;
    return f ? rd64(obj + (uint32_t)w64_call(c, f_field_get_offset, 1, f)) : 0;
}
/* The state of the game proper (SubSceneManagerMainGame.State); -1 = not in it (title, loading the scene). */
enum { GS_MAP = 1, GS_READY = 2, GS_PLAYER = 3, GS_RIDE = 4, GS_MENU = 5, GS_EVENT = 12, GS_BATTLE = 13, GS_TITLE = 14 };
MG int game_state(CPU *c)
{
    static uint64_t mi, mc;
    if (!mi) {
        uint64_t k = class_of(c, "Assembly-CSharp", "Last.Management", "SceneManager");
        mi = method_of(c, k, "get_Instance", 0); mc = method_of(c, k, "GetCurrentSubSceneManager", 0);
    }
    uint64_t sm = invoke(c, mi, 0, NULL, NULL), sub = sm ? invoke(c, mc, sm, NULL, NULL) : 0;
    if (!sub) return -1;
    uint64_t ks = class_of_object(c, sub);
    if (strcmp(class_name(c, ks), "SubSceneManagerMainGame")) return -1;
    uint64_t box = invoke(c, method_of(c, ks, "GetCurrentState", 0), sub, NULL, NULL);
    return box ? (int)rd32(box + 16) : -1;
}
#endif
