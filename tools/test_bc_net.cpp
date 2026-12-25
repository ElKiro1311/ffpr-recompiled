// test_bc_net.cpp - the BC safety net of gfx/hp_d3d11.cpp on a WARP device (no window).
//
// Built and run by tools/test_bc.py (Windows, mingw g++). The test calls D3D11 the way the
// runtime does for the game: each method address is classified the first time it is called
// and the answer is kept (runtime/src/native_call.c). WARP has BC support, so the test tells
// the net that it is missing; what the net must do then is give the same pixels as
// bc.cpp on textures the game believes are compressed.
#include <d3d11_4.h>
#include <dxgi1_6.h>

#include <direct.h>
#include <io.h>
#include <sys/stat.h>

#include <cstdarg>
#include <cstdio>
#include <map>
#include <random>
#include <vector>

#define mkdir(path, mode) _mkdir(path)
#include "../gfx/hp_d3d11.cpp"
#undef mkdir

extern "C" {
void w64_log(const char* fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    std::printf("    ");
    std::vprintf(fmt, ap);
    std::printf("\n");
    va_end(ap);
}
void* hp_wsi_host_open(uint32_t, uint32_t) { return nullptr; }
void* hp_wsi_window_handle(void) { return reinterpret_cast<void*>(1); }  // never open a window
void hp_wsi_present_begin(void) {}
void hp_wsi_present_end(void) {}
void w64_sem_release(uint64_t) {}
void w64_failure_facts(const char*) {}
void w64_failure_device(int) {}
void w64_failure_presented(void) {}
const char* hp_userdir(void) { return "."; }
}

static int g_failures, g_checks;
#define CHECK(ok, ...) do { g_checks++; if (!(ok)) { if (++g_failures <= 20) { std::printf("    FAIL line %d: ", __LINE__); \
    std::printf(__VA_ARGS__); std::printf("\n"); } } } while (0)

// ---- the runtime's side of a call into D3D11 ----
static std::map<uint64_t, int> g_kind_of;
template <class T> uint64_t word(T v) { return (uint64_t)v; }
template <class M, class... A> uint64_t guest(void* self, M method, A... args) {
    void** vt = *static_cast<void***>(self);
    const uint64_t fn = reinterpret_cast<uint64_t>(vt[vidx(method)]);
    auto it = g_kind_of.find(fn);
    if (it == g_kind_of.end()) it = g_kind_of.emplace(fn, hp_native_classify(self, fn)).first;
    const uint64_t a[14] = { word(self), word(args)... };
    if (it->second >= 40) return hp_native_trace(it->second, fn, a);
    return reinterpret_cast<NFn>(fn)(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10], a[11], a[12], a[13]);
}
template <class M> int kind_of(void* self, M method) {
    void** vt = *static_cast<void***>(self);
    return hp_native_classify(self, reinterpret_cast<uint64_t>(vt[vidx(method)]));
}

static ID3D11Device* dev;
static ID3D11DeviceContext* ctx;
static std::mt19937 rng(20240665);

static std::vector<uint8_t> random_bytes(size_t n) {
    std::vector<uint8_t> v(n);
    for (auto& b : v) b = uint8_t(rng());
    return v;
}
static uint32_t block_row(uint32_t fmt, uint32_t w) { return (w + 3) / 4 * hpbc::bc_block_bytes(fmt); }
static uint32_t block_rows(uint32_t h) { return (h + 3) / 4; }
static uint32_t bpp_of(uint32_t fmt) {
    uint32_t target = 0, bpp = 0;
    hpbc::bc_target_format(fmt, &target, &bpp);
    return bpp;
}
// What a level with these blocks has to look like.
static std::vector<uint8_t> plain(uint32_t fmt, const std::vector<uint8_t>& blocks, uint32_t w, uint32_t h) {
    std::vector<uint8_t> out((size_t)w * h * bpp_of(fmt));
    hpbc::decompress_level(fmt, blocks.data(), w, h, out.data(), w * bpp_of(fmt));
    return out;
}
// The pixels of one subresource, read back through a staging copy (not through the net).
static std::vector<uint8_t> read_back(ID3D11Texture2D* tex, uint32_t sub, uint32_t bpp) {
    D3D11_TEXTURE2D_DESC d;
    tex->GetDesc(&d);
    d.Usage = D3D11_USAGE_STAGING; d.BindFlags = 0; d.MiscFlags = 0; d.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    ID3D11Texture2D* copy = nullptr;
    if (FAILED(dev->CreateTexture2D(&d, nullptr, &copy))) return {};
    ctx->CopyResource(copy, tex);
    const uint32_t w = std::max(1u, d.Width >> (sub % d.MipLevels)), h = std::max(1u, d.Height >> (sub % d.MipLevels));
    std::vector<uint8_t> out((size_t)w * h * bpp);
    D3D11_MAPPED_SUBRESOURCE m;
    if (SUCCEEDED(ctx->Map(copy, sub, D3D11_MAP_READ, 0, &m))) {
        for (uint32_t y = 0; y < h; y++)
            std::memcpy(out.data() + (size_t)y * w * bpp, static_cast<uint8_t*>(m.pData) + (size_t)y * m.RowPitch, (size_t)w * bpp);
        ctx->Unmap(copy, sub);
    }
    copy->Release();
    return out;
}

static D3D11_TEXTURE2D_DESC desc(uint32_t fmt, uint32_t w, uint32_t h, uint32_t mips, uint32_t arr,
                                 D3D11_USAGE usage = D3D11_USAGE_DEFAULT) {
    D3D11_TEXTURE2D_DESC d = {};
    d.Width = w; d.Height = h; d.MipLevels = mips; d.ArraySize = arr;
    d.Format = DXGI_FORMAT(fmt); d.SampleDesc.Count = 1; d.Usage = usage;
    d.BindFlags = usage == D3D11_USAGE_STAGING ? 0 : D3D11_BIND_SHADER_RESOURCE;
    d.CPUAccessFlags = usage == D3D11_USAGE_STAGING ? D3D11_CPU_ACCESS_WRITE | D3D11_CPU_ACCESS_READ
                     : usage == D3D11_USAGE_DYNAMIC ? D3D11_CPU_ACCESS_WRITE : 0;
    return d;
}
static ID3D11Texture2D* create(const D3D11_TEXTURE2D_DESC& d, const D3D11_SUBRESOURCE_DATA* init) {
    ID3D11Texture2D* tex = nullptr;
    const HRESULT hr = HRESULT(uint32_t(guest(dev, &ID3D11Device::CreateTexture2D, &d, init, &tex)));
    CHECK(SUCCEEDED(hr) && tex, "CreateTexture2D fmt %u %ux%u: %#lx", unsigned(d.Format), d.Width, d.Height, (unsigned long)hr);
    return tex;
}
// Initial data for every subresource, rows of blocks further apart than they are long.
struct Init {
    std::vector<std::vector<uint8_t>> tight, padded;
    std::vector<D3D11_SUBRESOURCE_DATA> data;
    Init(uint32_t fmt, uint32_t w, uint32_t h, uint32_t mips, uint32_t arr, uint32_t pad) {
        tight.resize(mips * arr); padded.resize(mips * arr); data.resize(mips * arr);
        for (uint32_t i = 0; i < mips * arr; i++) {
            const uint32_t mw = std::max(1u, w >> (i % mips)), mh = std::max(1u, h >> (i % mips));
            const uint32_t row = block_row(fmt, mw), pitch = row + pad;
            tight[i] = random_bytes((size_t)row * block_rows(mh));
            padded[i] = random_bytes((size_t)pitch * block_rows(mh));
            for (uint32_t y = 0; y < block_rows(mh); y++)
                std::memcpy(&padded[i][(size_t)y * pitch], &tight[i][(size_t)y * row], row);
            data[i] = { padded[i].data(), pitch, 0 };
        }
    }
};
static void expect(ID3D11Texture2D* tex, uint32_t sub, uint32_t bpp, const std::vector<uint8_t>& want, const char* what, uint32_t fmt) {
    const std::vector<uint8_t> got = read_back(tex, sub, bpp);
    size_t i = 0;
    while (i < got.size() && i < want.size() && got[i] == want[i]) i++;
    CHECK(got.size() == want.size() && i == want.size(), "%s, fmt %u sub %u: differs at byte %zu of %zu", what, fmt, sub, i, want.size());
}

static void test_missing_bc() {
    g_bc_missing = true;

    // The game uses these methods on ordinary textures long before it meets a BC one.
    {
        D3D11_TEXTURE2D_DESC d = desc(DXGI_FORMAT_R8G8B8A8_UNORM, 8, 8, 1, 1);
        ID3D11Texture2D* tex = create(d, nullptr);
        const std::vector<uint8_t> px = random_bytes(8 * 8 * 4);
        guest(ctx, &ID3D11DeviceContext::UpdateSubresource, tex, 0u, nullptr, px.data(), 32u, 0u);
        expect(tex, 0, 4, px, "ordinary update", 28);
        ID3D11ShaderResourceView* view = nullptr;
        CHECK(SUCCEEDED(HRESULT(uint32_t(guest(dev, &ID3D11Device::CreateShaderResourceView, tex, nullptr, &view)))), "ordinary view");
        if (view) view->Release();
        ID3D11Texture2D* other = create(d, nullptr);
        const D3D11_BOX box = { 0, 0, 0, 8, 8, 1 };
        guest(ctx, &ID3D11DeviceContext::CopySubresourceRegion, other, 0u, 0u, 0u, 0u, tex, 0u, &box);
        expect(other, 0, 4, px, "ordinary copy", 28);
        ID3D11Texture2D* staging = create(desc(DXGI_FORMAT_R8G8B8A8_UNORM, 8, 8, 1, 1, D3D11_USAGE_STAGING), nullptr);
        D3D11_MAPPED_SUBRESOURCE m = {};
        guest(ctx, &ID3D11DeviceContext::Map, staging, 0u, D3D11_MAP_WRITE, 0u, &m);
        CHECK(m.pData && m.RowPitch >= 32, "ordinary map");
        guest(ctx, &ID3D11DeviceContext::Unmap, staging, 0u);
        other->Release(); staging->Release(); tex->Release();
    }

    const uint32_t formats[] = { 70, 71, 72, 73, 74, 75, 76, 77, 78, 79, 80, 81, 82, 83, 84, 97, 98, 99 };
    for (uint32_t fmt : formats) {
        const uint32_t bpp = bpp_of(fmt), w = 16, h = 12, mips = 5, arr = 2;
        uint32_t target = 0, unused = 0;
        hpbc::bc_target_format(fmt, &target, &unused);

        // initial data, padded rows, mips and layers
        Init init(fmt, w, h, mips, arr, 24);
        ID3D11Texture2D* tex = create(desc(fmt, w, h, mips, arr), init.data.data());
        if (!tex) continue;
        D3D11_TEXTURE2D_DESC got;
        tex->GetDesc(&got);
        CHECK(uint32_t(got.Format) == target, "fmt %u became %u, want %u", fmt, unsigned(got.Format), target);
        for (uint32_t i = 0; i < mips * arr; i++)
            expect(tex, i, bpp, plain(fmt, init.tight[i], std::max(1u, w >> (i % mips)), std::max(1u, h >> (i % mips))), "initial data", fmt);

        // UpdateSubresource: a block box inside the level, then whole small levels, where the
        // box (4x4) is larger than the level itself
        {
            const std::vector<uint8_t> before = plain(fmt, init.tight[0], w, h);
            const uint32_t row = block_row(fmt, 8), pitch = row + 8;
            const std::vector<uint8_t> blocks = random_bytes((size_t)pitch * 2);
            std::vector<uint8_t> tight((size_t)row * 2);
            for (uint32_t y = 0; y < 2; y++) std::memcpy(&tight[(size_t)y * row], &blocks[(size_t)y * pitch], row);
            const D3D11_BOX box = { 4, 4, 0, 12, 12, 1 };
            guest(ctx, &ID3D11DeviceContext::UpdateSubresource, tex, 0u, &box, blocks.data(), pitch, 0u);
            std::vector<uint8_t> want = before;
            const std::vector<uint8_t> patch = plain(fmt, tight, 8, 8);
            for (uint32_t y = 0; y < 8; y++)
                std::memcpy(&want[((size_t)(y + 4) * w + 4) * bpp], &patch[(size_t)y * 8 * bpp], 8 * bpp);
            expect(tex, 0, bpp, want, "box update", fmt);
        }
        for (uint32_t m = 2; m < mips; m++) {
            const uint32_t mw = std::max(1u, w >> m), mh = std::max(1u, h >> m), sub = mips + m;
            const std::vector<uint8_t> blocks = random_bytes((size_t)block_row(fmt, mw) * block_rows(mh));
            const D3D11_BOX box = { 0, 0, 0, (mw + 3) / 4 * 4, (mh + 3) / 4 * 4, 1 };
            guest(ctx, &ID3D11DeviceContext::UpdateSubresource, tex, sub, m & 1 ? &box : nullptr, blocks.data(), block_row(fmt, mw), 0u);
            expect(tex, sub, bpp, plain(fmt, blocks, mw, mh), "small level update", fmt);
        }
        {
            ID3D11DeviceContext1* ctx1 = nullptr;
            ctx->QueryInterface(__uuidof(ID3D11DeviceContext1), reinterpret_cast<void**>(&ctx1));
            const std::vector<uint8_t> blocks = random_bytes((size_t)block_row(fmt, 8) * 2);
            guest(ctx1, &ID3D11DeviceContext1::UpdateSubresource1, tex, 1u, nullptr, blocks.data(), block_row(fmt, 8), 0u, 0u);
            expect(tex, 1, bpp, plain(fmt, blocks, 8, 6), "UpdateSubresource1", fmt);
            ctx1->Release();
        }

        // Map a staging texture, write rows of blocks, copy it over level by level
        ID3D11Texture2D* staging = create(desc(fmt, w, h, mips, 1, D3D11_USAGE_STAGING), nullptr);
        ID3D11Texture2D* dst = create(desc(fmt, w, h, mips, 1), nullptr);
        for (uint32_t m = 0; staging && dst && m < mips; m++) {
            const uint32_t mw = std::max(1u, w >> m), mh = std::max(1u, h >> m), row = block_row(fmt, mw);
            const std::vector<uint8_t> blocks = random_bytes((size_t)row * block_rows(mh));
            D3D11_MAPPED_SUBRESOURCE map = {};
            const HRESULT hr = HRESULT(uint32_t(guest(ctx, &ID3D11DeviceContext::Map, staging, m, D3D11_MAP_WRITE, 0u, &map)));
            CHECK(SUCCEEDED(hr) && map.pData && map.RowPitch == row, "map fmt %u level %u: pitch %u, want %u", fmt, m, map.RowPitch, row);
            if (!map.pData || map.RowPitch != row) continue;
            std::memcpy(map.pData, blocks.data(), blocks.size());
            guest(ctx, &ID3D11DeviceContext::Unmap, staging, m);
            expect(staging, m, bpp, plain(fmt, blocks, mw, mh), "map and unmap", fmt);
            const D3D11_BOX box = { 0, 0, 0, (mw + 3) / 4 * 4, (mh + 3) / 4 * 4, 1 };
            guest(ctx, &ID3D11DeviceContext::CopySubresourceRegion, dst, m, 0u, 0u, 0u, staging, m, &box);
            expect(dst, m, bpp, plain(fmt, blocks, mw, mh), "box copy", fmt);
        }

        // a dynamic texture
        ID3D11Texture2D* dyn = create(desc(fmt, w, h, 1, 1, D3D11_USAGE_DYNAMIC), nullptr);
        if (dyn) {
            const std::vector<uint8_t> blocks = random_bytes((size_t)block_row(fmt, w) * block_rows(h));
            D3D11_MAPPED_SUBRESOURCE map = {};
            guest(ctx, &ID3D11DeviceContext::Map, dyn, 0u, D3D11_MAP_WRITE_DISCARD, 0u, &map);
            if (map.pData) std::memcpy(map.pData, blocks.data(), blocks.size());
            guest(ctx, &ID3D11DeviceContext::Unmap, dyn, 0u);
            expect(dyn, 0, bpp, plain(fmt, blocks, w, h), "dynamic", fmt);
        }

        // views: the game asks for them in the BC format, typeless textures in either colour space
        const bool typeless = fmt == 70 || fmt == 73 || fmt == 76 || fmt == 79 || fmt == 82 || fmt == 97;
        for (uint32_t view_fmt = fmt + (typeless ? 1 : 0); view_fmt <= fmt + (typeless ? 2 : 0); view_fmt++) {
            D3D11_SHADER_RESOURCE_VIEW_DESC vd = {};
            vd.Format = DXGI_FORMAT(view_fmt);
            vd.ViewDimension = D3D11_SRV_DIMENSION_TEXTURE2DARRAY;
            vd.Texture2DArray.MipLevels = mips;
            vd.Texture2DArray.ArraySize = arr;
            ID3D11ShaderResourceView* view = nullptr;
            const HRESULT hr = HRESULT(uint32_t(guest(dev, &ID3D11Device::CreateShaderResourceView, tex, &vd, &view)));
            CHECK(SUCCEEDED(hr) && view, "view %u of fmt %u: %#lx", view_fmt, fmt, (unsigned long)hr);
            if (view) view->Release();
        }
        if (dyn) dyn->Release();
        if (dst) dst->Release();
        if (staging) staging->Release();
        tex->Release();
    }
}

// With BC support nothing is classified differently and textures stay compressed.
static void test_with_bc() {
    g_bc_missing = false;
    g_kind_of.clear();
    CHECK(kind_of(dev, &ID3D11Device::CreateTexture2D) == NK_GENERIC, "CreateTexture2D is hooked");
    CHECK(kind_of(dev, &ID3D11Device::CreateShaderResourceView) == NK_GENERIC, "CreateShaderResourceView is hooked");
    CHECK(kind_of(ctx, &ID3D11DeviceContext::Map) == NK_REG8, "Map is hooked");
    CHECK(kind_of(ctx, &ID3D11DeviceContext::Unmap) == NK_REG4, "Unmap is hooked");
    CHECK(kind_of(ctx, &ID3D11DeviceContext::UpdateSubresource) == NK_REG8, "UpdateSubresource is hooked");
    CHECK(kind_of(ctx, &ID3D11DeviceContext::CopySubresourceRegion) == NK_GENERIC, "CopySubresourceRegion is hooked");
    Init init(77, 16, 16, 1, 1, 0);
    ID3D11Texture2D* tex = create(desc(77, 16, 16, 1, 1), init.data.data());
    if (!tex) return;
    D3D11_TEXTURE2D_DESC d;
    tex->GetDesc(&d);
    CHECK(d.Format == 77, "a BC3 texture became %u on a GPU with BC", unsigned(d.Format));
    BcTex* mark = bc_tex(tex);
    CHECK(!mark, "a mark on a GPU with BC");
    if (mark) mark->Release();
    tex->Release();
}

int main() {
    // the real device creation, which asks the GPU about BC (WARP has it)
    void* d = nullptr;
    void* c = nullptr;
    const int32_t hr = hp_d3d11_create_device(nullptr, D3D_DRIVER_TYPE_WARP, 0, nullptr, 0, D3D11_SDK_VERSION, &d, nullptr, &c);
    if (hr < 0 || !d || !c) {
        std::printf("    FAIL: no WARP device (%#x)\n", unsigned(hr));
        return 2;
    }
    dev = static_cast<ID3D11Device*>(d);
    ctx = static_cast<ID3D11DeviceContext*>(c);
    CHECK(!g_bc_missing, "WARP has BC but the probe says it is missing");
    test_missing_bc();
    test_with_bc();
    std::printf("safety net on WARP: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures ? 1 : 0;
}
