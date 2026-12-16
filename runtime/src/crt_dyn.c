/*
 * crt_dyn.c - VCRUNTIME140.dll and the Universal CRT (api-ms-win-crt-*) for plug-ins that link the
 * C runtime as DLLs. Unity's own modules carry theirs inside; Square Enix's sead.dll (audio) and
 * DiskUtilsWinAPI.dll do not.
 *
 * Win64 differences that matter here: `long` is 32 bits and wchar_t 16, so printf/scanf formats
 * go through their own code instead of the host's.
 */
#define _GNU_SOURCE
#include "w64.h"
#include "eh64.h"
#include <errno.h>
#include <math.h>
#include <pthread.h>

/* ------------------------------------------------------------------ vcruntime */
static void memset_(CPU *c) { uint64_t d = A(0); memset(AP(0), AI(1), (size_t)A(2)); RET(d); }
static void memcpy_(CPU *c) { uint64_t d = A(0); memmove(AP(0), AP(1), (size_t)A(2)); RET(d); }
static void memcmp_(CPU *c) { RET((int64_t)memcmp(AP(0), AP(1), (size_t)A(2))); }
static void memchr_(CPU *c) { RET((uintptr_t)memchr(AP(0), AI(1), (size_t)A(2))); }
static void strchr_(CPU *c) { RET((uintptr_t)strchr(AS(0), AI(1))); }
static void strrchr_(CPU *c) { RET((uintptr_t)strrchr(AS(0), AI(1))); }
static void strstr_(CPU *c) { RET((uintptr_t)strstr(AS(0), AS(1))); }
static void terminate_(CPU *c) { w64_fatal(c, "std::terminate"); }
static void purecall_(CPU *c) { w64_fatal(c, "pure virtual call"); }
static void abort_(CPU *c) { w64_fatal(c, "abort()"); }
static void eh_handler_(CPU *c) { w64_fatal(c, "exception handler called directly"); }  /* eh64.c reads its tables */
static void nop_(CPU *c) { RETV(); }
static void zero_(CPU *c) { RET(0); }
/* __std_exception_data { const char *what; bool do_free; } */
static void std_exception_copy_(CPU *c)
{
    uint64_t from = A(0), to = A(1), what = rd64(from);
    if (rd8(from + 8) && what) { wr64(to, (uintptr_t)strdup((const char *)(uintptr_t)what)); wr8(to + 8, 1); }
    else { wr64(to, what); wr8(to + 8, 0); }
    RETV();
}
static void std_exception_destroy_(CPU *c)
{
    uint64_t d = A(0);
    if (rd8(d + 8)) free((void *)(uintptr_t)rd64(d));
    wr64(d, 0); wr8(d + 8, 0);
    RETV();
}
static void CxxThrowException_(CPU *c)
{
    uint64_t obj = A(0), ti = A(1), ret = rd64(c->rsp);
    c->rsp += 8;                                   /* consume the return address like a ret */
    if (es3_eh_throw(c, ret, obj, ti)) return;     /* does not come back when something catches */
    c->rsp -= 8;
    w64_fatal(c, "uncaught C++ exception (throw info %#llx)", (unsigned long long)ti);
}

/* ------------------------------------------------------------------ heap */
static void malloc_(CPU *c) { size_t n = (size_t)A(0); RET((uintptr_t)malloc(n ? n : 1)); }
static void calloc_(CPU *c) { size_t n = (size_t)A(0), s = (size_t)A(1); RET((uintptr_t)calloc(n ? n : 1, s ? s : 1)); }
static void realloc_(CPU *c) { size_t n = (size_t)A(1); RET((uintptr_t)realloc(AP(0), n ? n : 1)); }
static void free_(CPU *c) { free(AP(0)); RETV(); }
static void aligned_malloc_(CPU *c)
{
    void *p = NULL; size_t al = (size_t)A(1) < 8 ? 8 : (size_t)A(1);
    if (posix_memalign(&p, al, A(0) ? (size_t)A(0) : 1)) p = NULL;
    RET((uintptr_t)p);
}

/* ------------------------------------------------------------------ runtime start-up */
static void initterm_(CPU *c)
{
    for (uint64_t p = A(0), e = A(1); p < e; p += 8) if (rd64(p)) w64_call(c, rd64(p), 0);
    RETV();
}
static void initterm_e_(CPU *c)
{
    for (uint64_t p = A(0), e = A(1); p < e; p += 8) {
        uint32_t r = rd64(p) ? (uint32_t)w64_call(c, rd64(p), 0) : 0;
        if (r) RET(r);
    }
    RET(0);
}
static void errno_(CPU *c) { static __thread int32_t e; RET((uintptr_t)&e); }
/* _beginthreadex(security, stack, start, arg, flags, &id) has CreateThread's argument order */
static void beginthreadex_(CPU *c)
{
    w64_fn f = w64_find("KERNEL32.dll", "CreateThread");
    if (!f) RET(0);
    f(c);
}

/* ------------------------------------------------------------------ math */
#define M1F(n) static void n##_(CPU *c) { RETF(n(AF(0))); }
#define M2F(n) static void n##_(CPU *c) { RETF(n(AF(0), AF(1))); }
#define M1D(n) static void n##_(CPU *c) { RETD(n(AD(0))); }
#define M2D(n) static void n##_(CPU *c) { RETD(n(AD(0), AD(1))); }
M1F(expf) M1F(truncf) M1F(logf) M1F(log10f) M1F(log2f) M1F(cosf) M1F(sinf) M1F(tanf) M1F(acosf) M1F(asinf) M1F(atanf)
M1F(sqrtf) M1F(floorf) M1F(ceilf) M1F(roundf) M1F(tanhf) M1F(sinhf) M1F(coshf) M1F(exp2f)
M2F(powf) M2F(atan2f) M2F(fmodf)
M1D(exp) M1D(trunc) M1D(log) M1D(log10) M1D(log2) M1D(cos) M1D(sin) M1D(tan) M1D(acos) M1D(asin) M1D(atan)
M1D(sqrt) M1D(floor) M1D(ceil) M1D(round) M1D(tanh) M1D(sinh) M1D(cosh)
M2D(pow) M2D(atan2) M2D(fmod)
static void finite_(CPU *c) { RET(isfinite(AD(0)) ? 1 : 0); }
static void isnan_(CPU *c) { RET(isnan(AD(0)) ? 1 : 0); }
static void modff_(CPU *c) { float i, f = modff(AF(0), &i); memcpy(AP(1), &i, 4); RETF(f); }
static void modf_(CPU *c) { double i, f = modf(AD(0), &i); memcpy(AP(1), &i, 8); RETD(f); }
static void ldexp_(CPU *c) { RETD(ldexp(AD(0), AI(1))); }

/* ------------------------------------------------------------------ strings */
static void strcmp_(CPU *c) { int r = strcmp(AS(0), AS(1)); RET((int64_t)(r < 0 ? -1 : r > 0)); }
static void strncmp_(CPU *c) { int r = strncmp(AS(0), AS(1), (size_t)A(2)); RET((int64_t)(r < 0 ? -1 : r > 0)); }
static void stricmp_(CPU *c) { int r = strcasecmp(AS(0), AS(1)); RET((int64_t)r); }
static void strlen_(CPU *c) { RET(strlen(AS(0))); }
static void strnlen_(CPU *c) { RET(strnlen(AS(0), (size_t)A(1))); }
static void strcpy_s_(CPU *c)
{
    char *d = AP(0); size_t cap = (size_t)A(1); const char *s = AS(2);
    if (!d || !cap) RET(22);
    size_t n = s ? strlen(s) : 0;
    if (!s || n + 1 > cap) { d[0] = 0; RET(s ? 34 : 22); }
    memcpy(d, s, n + 1);
    RET(0);
}
static void strncpy_s_(CPU *c)
{
    char *d = AP(0); size_t cap = (size_t)A(1), cnt = (size_t)A(3); const char *s = AS(2);
    if (!d || !cap) RET(22);
    size_t n = s ? strnlen(s, cnt) : 0;
    if (n + 1 > cap) { if (cnt != (size_t)-1) { d[0] = 0; RET(34); } n = cap - 1; }
    if (n) memcpy(d, s, n);
    d[n] = 0;
    RET(0);
}
static void strcat_s_(CPU *c)
{
    char *d = AP(0); size_t cap = (size_t)A(1); const char *s = AS(2);
    if (!d || !cap || !s) RET(22);
    size_t l = strnlen(d, cap), n = strlen(s);
    if (l + n + 1 > cap) { d[0] = 0; RET(34); }
    memcpy(d + l, s, n + 1);
    RET(0);
}
static void memcpy_s_(CPU *c)
{
    size_t cap = (size_t)A(1), n = (size_t)A(3);
    if (!n) RET(0);
    if (!A(0)) RET(22);
    if (!A(2) || n > cap) { memset(AP(0), 0, cap); RET(A(2) ? 34 : 22); }
    memmove(AP(0), AP(2), n);
    RET(0);
}

/* ------------------------------------------------------------------ utility */
static __thread uint32_t t_rand = 1;
static void srand_(CPU *c) { t_rand = AU(0); RETV(); }
static void rand_(CPU *c) { t_rand = t_rand * 214013u + 2531011u; RET((t_rand >> 16) & 0x7FFF); }   /* MSVC's generator */
static __thread struct { CPU *c; uint64_t cmp; } t_sort;
static int sort_cmp(const void *a, const void *b)
{
    return (int32_t)w64_call(t_sort.c, t_sort.cmp, 2, (uint64_t)(uintptr_t)a, (uint64_t)(uintptr_t)b);
}
static void qsort_(CPU *c)
{
    __typeof__(t_sort) old = t_sort;                /* a comparison may sort too */
    void *base = AP(0); size_t n = (size_t)A(1), sz = (size_t)A(2);
    t_sort.c = c; t_sort.cmp = A(3);
    if (n > 1) qsort(base, n, sz, sort_cmp);
    t_sort = old;
    RETV();
}
static void atoi_(CPU *c) { RET((int64_t)(int32_t)strtol(AS(0), NULL, 10)); }
static void atof_(CPU *c) { RETD(strtod(AS(0), NULL)); }

/* ------------------------------------------------------------------ stdio */
/* Win64 scanf format -> host: `l` before an integer conversion is 32 bits there, I64 is ll. Every
 * argument of scanf is a pointer, one per 8-byte slot of the va_list. */
static void fix_scan(const char *f, char *o, size_t cap)
{
    size_t n = 0;
    while (*f && n + 4 < cap) {
        if (*f != '%') { o[n++] = *f++; continue; }
        o[n++] = *f++;
        while ((*f == '*' || (*f >= '0' && *f <= '9')) && n + 4 < cap) o[n++] = *f++;
        if (!strncmp(f, "I64", 3)) { o[n++] = 'l'; o[n++] = 'l'; f += 3; }
        else if (f[0] == 'l' && f[1] != 'l' && f[1] && strchr("diouxX", f[1])) f++;
        if (*f == '[') { do o[n++] = *f++; while (*f && *f != ']' && n + 4 < cap); }
        if (*f) o[n++] = *f++;
    }
    o[n] = 0;
}
/* (options, buffer, count, format, locale, arglist) */
static void vsscanf_(CPU *c)
{
    char fmt[512]; void *p[16];
    size_t cnt = (size_t)A(2);
    const char *src = AS(1);
    char *tmp = cnt != (size_t)-1 ? strndup(src, cnt) : NULL;
    uint64_t va = A(5);
    fix_scan(AS(3), fmt, sizeof fmt);
    for (int i = 0; i < 16; i++) p[i] = (void *)(uintptr_t)rd64(va + 8 * (uint64_t)i);
    int r = sscanf(tmp ? tmp : src, fmt, p[0], p[1], p[2], p[3], p[4], p[5], p[6], p[7], p[8], p[9], p[10], p[11], p[12], p[13], p[14], p[15]);
    free(tmp);
    RET((int64_t)r);
}
static void vsprintf_s_(CPU *c)
{
    size_t cap = (size_t)A(2);
    w64_va v = { NULL, 0, A(5) };
    int n = w64_vformat(AP(1), cap, AS(3), &v);
    if (A(1) && cap && (size_t)n >= cap) { wr8(A(1), 0); RET((int64_t)-1); }
    RET((int64_t)n);
}
static void vsprintf_(CPU *c)                       /* __stdio_common_vsprintf: counts like snprintf with option 2 */
{
    size_t cap = (size_t)A(2); uint64_t opt = A(0);
    w64_va v = { NULL, 0, A(5) };
    int n = w64_vformat(A(1) ? AP(1) : NULL, A(1) ? cap : 0, AS(3), &v);
    RET((int64_t)((A(1) && (size_t)n >= cap && !(opt & 2)) ? -1 : n));
}
/* (options, buffer, capacity, max count, format, locale, arglist) */
static void vsnprintf_s_(CPU *c)
{
    size_t cap = (size_t)A(2), cnt = (size_t)A(3);
    w64_va v = { NULL, 0, A(6) };
    size_t lim = cnt != (size_t)-1 && cnt + 1 < cap ? cnt + 1 : cap;
    int n = w64_vformat(AP(1), lim, AS(4), &v);
    RET((int64_t)((size_t)n >= lim ? -1 : n));
}

#define VC "VCRUNTIME140.dll"
#define RT_ "api-ms-win-crt-runtime-l1-1-0.dll"
#define HP_ "api-ms-win-crt-heap-l1-1-0.dll"
#define MA_ "api-ms-win-crt-math-l1-1-0.dll"
#define ST_ "api-ms-win-crt-string-l1-1-0.dll"
#define UT_ "api-ms-win-crt-utility-l1-1-0.dll"
#define IO_ "api-ms-win-crt-stdio-l1-1-0.dll"
#define CV_ "api-ms-win-crt-convert-l1-1-0.dll"
#define E1(d, n) { d, #n, n##_ }
static const w64_export_t crt_exports[] = {
    E1(VC, memset), E1(VC, memcpy), { VC, "memmove", memcpy_ }, E1(VC, memcmp), E1(VC, memchr),
    E1(VC, strchr), E1(VC, strrchr), E1(VC, strstr),
    { VC, "__std_terminate", terminate_ }, { VC, "_purecall", purecall_ }, { VC, "__std_type_info_destroy_list", nop_ },
    { VC, "__std_exception_copy", std_exception_copy_ }, { VC, "__std_exception_destroy", std_exception_destroy_ },
    { VC, "_CxxThrowException", CxxThrowException_ }, { VC, "__CxxFrameHandler3", eh_handler_ },
    { "VCRUNTIME140_1.dll", "__CxxFrameHandler4", eh_handler_ }, { VC, "__C_specific_handler", eh_handler_ },
    { VC, "__telemetry_main_invoke_trigger", nop_ }, { VC, "__telemetry_main_return_trigger", nop_ },
    E1(HP_, malloc), E1(HP_, calloc), E1(HP_, realloc), E1(HP_, free), { HP_, "_callnewh", zero_ },
    { HP_, "_aligned_malloc", aligned_malloc_ }, { HP_, "_aligned_free", free_ }, { HP_, "_set_new_mode", zero_ },
    { RT_, "_initterm", initterm_ }, { RT_, "_initterm_e", initterm_e_ }, { RT_, "_cexit", nop_ },
    { RT_, "_crt_atexit", zero_ }, { RT_, "_execute_onexit_table", zero_ }, { RT_, "_register_onexit_function", zero_ },
    { RT_, "_initialize_onexit_table", zero_ }, { RT_, "_initialize_narrow_environment", zero_ },
    { RT_, "_configure_narrow_argv", zero_ }, { RT_, "_seh_filter_dll", zero_ }, { RT_, "_errno", errno_ },
    { RT_, "_beginthreadex", beginthreadex_ }, { RT_, "terminate", terminate_ }, { RT_, "abort", abort_ },
    { RT_, "_invalid_parameter_noinfo", nop_ }, { RT_, "_invalid_parameter_noinfo_noreturn", abort_ },
    E1(MA_, expf), E1(MA_, truncf), E1(MA_, logf), E1(MA_, log10f), E1(MA_, log2f), E1(MA_, cosf), E1(MA_, sinf), E1(MA_, tanf),
    E1(MA_, acosf), E1(MA_, asinf), E1(MA_, atanf), E1(MA_, sqrtf), E1(MA_, floorf), E1(MA_, ceilf), E1(MA_, roundf),
    E1(MA_, tanhf), E1(MA_, sinhf), E1(MA_, coshf), E1(MA_, exp2f), E1(MA_, powf), E1(MA_, atan2f), E1(MA_, fmodf),
    E1(MA_, exp), E1(MA_, trunc), E1(MA_, log), E1(MA_, log10), E1(MA_, log2), E1(MA_, cos), E1(MA_, sin), E1(MA_, tan),
    E1(MA_, acos), E1(MA_, asin), E1(MA_, atan), E1(MA_, sqrt), E1(MA_, floor), E1(MA_, ceil), E1(MA_, round),
    E1(MA_, tanh), E1(MA_, sinh), E1(MA_, cosh), E1(MA_, pow), E1(MA_, atan2), E1(MA_, fmod),
    { MA_, "_finite", finite_ }, { MA_, "_isnan", isnan_ }, E1(MA_, modff), E1(MA_, modf), E1(MA_, ldexp),
    E1(ST_, strcmp), E1(ST_, strncmp), { ST_, "_stricmp", stricmp_ }, E1(ST_, strlen), E1(ST_, strnlen),
    E1(ST_, strcpy_s), E1(ST_, strncpy_s), E1(ST_, strcat_s), E1(ST_, memcpy_s),
    E1(UT_, rand), E1(UT_, srand), E1(UT_, qsort), E1(CV_, atoi), E1(CV_, atof),
    { IO_, "__stdio_common_vsscanf", vsscanf_ }, { IO_, "__stdio_common_vsprintf_s", vsprintf_s_ },
    { IO_, "__stdio_common_vsprintf", vsprintf_ }, { IO_, "__stdio_common_vsnprintf_s", vsnprintf_s_ },
    { 0 }
};
__attribute__((constructor(102))) static void crt_dyn_init(void) { w64_register(crt_exports); }
