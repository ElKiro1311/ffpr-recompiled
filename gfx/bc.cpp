// bc.cpp - CPU decompression of BCn blocks. Own implementation from the BCn
// block layouts (endpoint/index bit fields and interpolation tables of the
// format specifications). See bc.h for the format mapping.

#include "bc.h"
#include "bc7tables.h"

#include <cstring>

namespace hpbc {
namespace {

  inline uint16_t rd16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0] | (p[1] << 8));
  }
  inline uint32_t rd32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
  }

  // ---- BC1/BC2/BC3 colour block: endpoints in RGB565, 2-bit indices ----

  struct Color565 {
    uint8_t r, g, b;
  };

  inline Color565 expand565(uint16_t c) {
    const uint32_t r = (c >> 11) & 31, g = (c >> 5) & 63, b = c & 31;
    return Color565{static_cast<uint8_t>((r << 3) | (r >> 2)),
                    static_cast<uint8_t>((g << 2) | (g >> 4)),
                    static_cast<uint8_t>((b << 3) | (b >> 2))};
  }

  // out[4] RGBA8 colours; alpha_mode: 0 = BC1 (index 3 may be transparent),
  // 1 = always four colours and opaque (BC2/BC3 colour part).
  void decode_color_block(const uint8_t* blk, bool four_color, uint8_t out[4][4]) {
    const uint16_t c0 = rd16(blk), c1 = rd16(blk + 2);
    const Color565 a = expand565(c0);
    const Color565 b = expand565(c1);
    const bool four = four_color || c0 > c1;
    Color565 cols[4] = {a, b, {}, {}};
    if (four) {
      cols[2] = Color565{static_cast<uint8_t>((2 * a.r + b.r) / 3),
                         static_cast<uint8_t>((2 * a.g + b.g) / 3),
                         static_cast<uint8_t>((2 * a.b + b.b) / 3)};
      cols[3] = Color565{static_cast<uint8_t>((a.r + 2 * b.r) / 3),
                         static_cast<uint8_t>((a.g + 2 * b.g) / 3),
                         static_cast<uint8_t>((a.b + 2 * b.b) / 3)};
    } else {
      cols[2] = Color565{static_cast<uint8_t>((a.r + b.r) / 2),
                         static_cast<uint8_t>((a.g + b.g) / 2),
                         static_cast<uint8_t>((a.b + b.b) / 2)};
    }
    const uint32_t idx = rd32(blk + 4);
    for (int i = 0; i < 16; i++) {
      const int sel = static_cast<int>((idx >> (2 * i)) & 3);
      out[i][0] = cols[sel].r;
      out[i][1] = cols[sel].g;
      out[i][2] = cols[sel].b;
      out[i][3] = (!four && sel == 3) ? 0 : 255;
    }
  }

  // ---- BC3 alpha / BC4 / BC5 block: endpoints a0, a1 in bytes 0 and 1, then
  // sixteen 3-bit indices, LSB first, in bytes 2..7. a0 > a1 gives six values
  // between the endpoints (sevenths); otherwise four (fifths) plus the two
  // extremes of the format. ----

  int interp_alpha(int a0, int a1, int sel, int lo, int hi) {
    if (sel == 0) return a0;
    if (sel == 1) return a1;
    if (a0 > a1) return ((8 - sel) * a0 + (sel - 1) * a1) / 7;
    if (sel == 6) return lo;
    if (sel == 7) return hi;
    return ((6 - sel) * a0 + (sel - 1) * a1) / 5;
  }

  uint8_t alpha_value(uint8_t a0, uint8_t a1, int sel) {
    return static_cast<uint8_t>(interp_alpha(a0, a1, sel, 0, 255));
  }

  // SNORM: signed endpoints, stored as signed bytes. -128 means -1.0 like -127
  // and is read as -127; the two extremes are -127 and 127.
  uint8_t alpha_value_signed(uint8_t a0b, uint8_t a1b, int sel) {
    int a0 = static_cast<int8_t>(a0b), a1 = static_cast<int8_t>(a1b);
    const bool six = a0 > a1;
    if (a0 < -127) a0 = -127;
    if (a1 < -127) a1 = -127;
    int v;
    if (sel == 0) v = a0;
    else if (sel == 1) v = a1;
    else if (six) v = ((8 - sel) * a0 + (sel - 1) * a1) / 7;
    else if (sel == 6) v = -127;
    else if (sel == 7) v = 127;
    else v = ((6 - sel) * a0 + (sel - 1) * a1) / 5;
    return static_cast<uint8_t>(static_cast<int8_t>(v));
  }

  // (only bytes 2..7: a BC4 block is eight bytes, and the last one of a texture may end where its memory does)
  int alpha_index(const uint8_t* blk, int pixel) {
    const uint64_t v = rd32(blk + 2) | (static_cast<uint64_t>(rd16(blk + 6)) << 32);
    return static_cast<int>((v >> (pixel * 3)) & 7);
  }

  // ---- BC7 ----
  // Bit layouts per mode (mode, partition, rotation, selector, colour bits,
  // alpha bits, p-bits, index bits), LSB-first within the 128-bit block:
  //   0: 1, 4, 0, 0, 4x18, 0, 6 (one per endpoint), 3; three subsets
  //   1: 2, 6, 0, 0, 6x12, 0, 2 (one per subset), 3; two subsets
  //   2: 3, 6, 0, 0, 5x18, 0, 0, 2; three subsets
  //   3: 4, 6, 0, 0, 7x12, 0, 4 (one per endpoint), 2; two subsets
  //   4: 5, 0, 2, 1, 5x6, 6x2, 0, 2 and 3; one subset
  //   5: 6, 0, 2, 0, 7x6, 8x2, 0, 2 and 2; one subset
  //   6: 7, 0, 0, 0, 7x6, 7x2, 2 (one per endpoint), 4; one subset
  //   7: 8, 6, 0, 0, 5x12, 5x4, 4 (one per endpoint), 2; two subsets
  // Endpoints are stored channel by channel (all R, then G, then B, then A;
  // within a channel: subset, then endpoint), p-bits after the endpoints,
  // then the index set(s). One pixel of each subset, its anchor, stores one
  // index bit less (pixel 0 for the first subset, the anchor tables of
  // bc7tables.h for the others); modes 4 and 5 do so with pixel 0 of each set.
  // Every mode is exactly 128 bits.

  struct Bc7Reader {
    const uint8_t* p;
    int pos = 0;
    uint32_t get(int n) {
      uint32_t v = 0;
      for (int i = 0; i < n; i++, pos++)
        v |= static_cast<uint32_t>((p[pos / 8] >> (pos % 8)) & 1) << i;
      return v;
    }
  };

  inline uint8_t bc7_unquantize(uint32_t v, int bits) {
    if (bits >= 8) return static_cast<uint8_t>(v & 0xFF);
    uint32_t r = v;
    int s = bits;
    while (s < 8) { r = (r << bits) | v; s += bits; }
    return static_cast<uint8_t>((r >> (s - 8)) & 0xFF);
  }

  inline uint8_t bc7_interp(uint8_t a, uint8_t b, int w) {
    return static_cast<uint8_t>(((64 - w) * a + w * b + 32) >> 6);
  }

  constexpr int kW2[4] = {0, 21, 43, 64};
  constexpr int kW3[8] = {0, 9, 18, 27, 37, 46, 55, 64};
  constexpr int kW4[16] = {0, 4, 9, 13, 17, 21, 26, 30, 34, 38, 43, 47, 51, 55, 60, 64};
  const int* bc7_weights(int bits) {
    return bits == 2 ? kW2 : bits == 3 ? kW3 : kW4;
  }

  void decode_bc7_block(const uint8_t* blk, uint8_t out[16][4]) {
    Bc7Reader r{blk, 0};
    int mode = -1;
    for (int i = 0; i < 8; i++)
      if (r.get(1)) { mode = i; break; }
    if (mode < 0) {  // reserved mode, no encoder writes it: opaque black, as Pillow
      for (int i = 0; i < 16; i++) {
        out[i][0] = out[i][1] = out[i][2] = 0;
        out[i][3] = 255;
      }
      return;
    }
    // partbits, subsets, colour bits, alpha bits, p-bit kind (0 none,
    // 1 per endpoint, 2 per subset), index bits of the single-set modes
    static const int kMode[8][6] = {
      {4, 3, 4, 0, 1, 3},
      {6, 2, 6, 0, 2, 3},
      {6, 3, 5, 0, 0, 2},
      {6, 2, 7, 0, 1, 2},
      {0, 1, 5, 6, 0, 0},
      {0, 1, 7, 8, 0, 0},
      {0, 1, 7, 7, 1, 4},
      {6, 2, 5, 5, 1, 2},
    };
    const int* m = kMode[mode];
    const int subsets = m[1];
    const uint32_t part = m[0] ? r.get(m[0]) : 0;
    const uint32_t rotation = mode >= 4 && mode <= 5 ? r.get(2) : 0;
    const uint32_t selector = mode == 4 ? r.get(1) : 0;

    uint32_t raw[3][2][4] = {};
    for (int c = 0; c < 3; c++)
      for (int s = 0; s < subsets; s++)
        for (int e = 0; e < 2; e++) raw[s][e][c] = r.get(m[2]);
    if (m[3])
      for (int s = 0; s < subsets; s++)
        for (int e = 0; e < 2; e++) raw[s][e][3] = r.get(m[3]);
    uint32_t pbit[3][2] = {};
    if (m[4] == 1)
      for (int s = 0; s < subsets; s++)
        for (int e = 0; e < 2; e++) pbit[s][e] = r.get(1);
    else if (m[4] == 2)
      for (int s = 0; s < subsets; s++) pbit[s][0] = pbit[s][1] = r.get(1);

    uint8_t ep[3][2][4] = {};
    for (int s = 0; s < subsets; s++) {
      const uint32_t pb[2] = {pbit[s][0], pbit[s][1]};
      for (int e = 0; e < 2; e++)
        for (int c = 0; c < 4; c++) {
          const int bits = c < 3 ? m[2] : m[3];
          if (!bits) continue;
          ep[s][e][c] = m[4] ? bc7_unquantize((raw[s][e][c] << 1) | pb[e], bits + 1)
                             : bc7_unquantize(raw[s][e][c], bits);
        }
    }
    const unsigned char* parttab = subsets == 1 ? nullptr
                         : mode == 0 ? kBc7PartMode0[part]
                         : mode == 2 ? kBc7Part3Sub[part]
                                     : kBc7Part2Sub[part];

    int wc[16], wa[16];
    if (mode == 4 || mode == 5) {
      // Two index sets, each with its first index truncated by one bit.
      // Mode 4 stores a 2-bit set then a 3-bit set; the selector bit chooses
      // which set drives colour (0: the 2-bit set) and which alpha.
      // Mode 5 stores two 2-bit sets, colour first, then alpha.
      auto read_set = [&](int bits, int* dst) {
        const int* tw = bc7_weights(bits);
        dst[0] = tw[r.get(bits - 1)];
        for (int i = 1; i < 16; i++) dst[i] = tw[r.get(bits)];
      };
      if (mode == 4) {
        int set1[16], set2[16];
        read_set(2, set1);
        read_set(3, set2);
        const int* from_color = selector ? set2 : set1;
        const int* from_alpha = selector ? set1 : set2;
        for (int i = 0; i < 16; i++) { wc[i] = from_color[i]; wa[i] = from_alpha[i]; }
      } else {
        read_set(2, wc);
        read_set(2, wa);
      }
    } else {
      const int* tw = bc7_weights(m[5]);
      int anchor1 = 0, anchor2 = 0;  // anchors of the second and third subset
      if (subsets == 2) {
        anchor1 = kBc7Anchor2[part];
      } else if (subsets == 3) {
        anchor1 = kBc7Anchor3a[part];
        anchor2 = kBc7Anchor3b[part];
      }
      for (int i = 0; i < 16; i++) {
        const bool anchor = i == 0 || (subsets > 1 && i == anchor1) || (subsets > 2 && i == anchor2);
        wc[i] = tw[r.get(m[5] - (anchor ? 1 : 0))];
      }
      for (int i = 0; i < 16; i++) wa[i] = wc[i];
    }

    for (int i = 0; i < 16; i++) {
      const int s = parttab ? parttab[i] : 0;
      uint8_t px[4];
      for (int c = 0; c < 3; c++) px[c] = bc7_interp(ep[s][0][c], ep[s][1][c], wc[i]);
      px[3] = m[3] ? bc7_interp(ep[s][0][3], ep[s][1][3], wa[i]) : 255;
      if (rotation >= 1 && rotation <= 3) {
        const uint8_t t = px[3];
        px[3] = px[rotation - 1];
        px[rotation - 1] = t;
      }
      std::memcpy(out[i], px, 4);
    }
  }

  // BC6H is not written: none of the textures read from the games uses it, and
  // Unity decompresses on its own what the device reports as unsupported.
  // decompress_level says no and the safety net leaves the texture black.

} // namespace

  bool is_bc_format(uint32_t f) {
    return (f >= 70 && f <= 84) || (f >= 94 && f <= 99);
  }

  uint32_t bc_block_bytes(uint32_t f) {
    if (f >= 70 && f <= 72) return 8;                    // BC1
    if ((f >= 73 && f <= 78) || (f >= 82 && f <= 84)) return 16; // BC2/BC3/BC5
    if (f >= 79 && f <= 81) return 8;                    // BC4
    if (f >= 94 && f <= 99) return 16;                   // BC6H/BC7
    return 0;
  }

  bool bc_target_format(uint32_t f, uint32_t* target, uint32_t* bpp) {
    if (!is_bc_format(f)) return false;
    if (f >= 94 && f <= 96) {                                   // BC6H -> RGBA16F
      *target = (f == 94) ? 9 : 10; *bpp = 8;
    } else if (f >= 79 && f <= 81) {                            // BC4 -> R8
      *target = (f == 79) ? 60 : (f == 81) ? 63 : 61; *bpp = 1;
    } else if (f >= 82 && f <= 84) {                            // BC5 -> RG8
      *target = (f == 82) ? 48 : (f == 84) ? 51 : 49; *bpp = 2;
    } else {                                                    // BC1/2/3/7 -> RGBA8
      const bool typeless = (f == 70 || f == 73 || f == 76 || f == 97);
      const bool srgb = (f == 72 || f == 75 || f == 78 || f == 99);
      *target = typeless ? 27 : srgb ? 29 : 28; *bpp = 4;
    }
    return true;
  }

  bool decompress_level(uint32_t fmt, const uint8_t* src, uint32_t w, uint32_t h,
                        uint8_t* dst, uint32_t pitch, uint32_t src_pitch) {
    if (!src || !dst || w == 0 || h == 0) return false;
    uint32_t target = 0, bpp = 0;
    if (!bc_target_format(fmt, &target, &bpp)) return false;
    if (fmt >= 94 && fmt <= 96) return false;                   // BC6H
    if (pitch < w * bpp) return false;
    const uint32_t bb = bc_block_bytes(fmt);
    const uint32_t bw = (w + 3) / 4, bh = (h + 3) / 4;
    if (!src_pitch) src_pitch = bw * bb;

    for (uint32_t by = 0; by < bh; by++) {
      for (uint32_t bx = 0; bx < bw; bx++) {
        const uint8_t* blk = src + static_cast<size_t>(by) * src_pitch + static_cast<size_t>(bx) * bb;
        uint8_t px[16][4] = {};

        if (fmt <= 72) {                                 // BC1
          decode_color_block(blk, false, px);
        } else if (fmt <= 75) {                          // BC2
          decode_color_block(blk + 8, true, px);
          for (int i = 0; i < 16; i++) {
            const uint8_t nib = (i & 1) ? (blk[i / 2] >> 4) : (blk[i / 2] & 15);
            px[i][3] = static_cast<uint8_t>((nib << 4) | nib);
          }
        } else if (fmt <= 78) {                          // BC3
          decode_color_block(blk + 8, true, px);
          for (int i = 0; i < 16; i++)
            px[i][3] = alpha_value(blk[0], blk[1], alpha_index(blk, i));
        } else if (fmt <= 81) {                          // BC4
          for (int i = 0; i < 16; i++)
            px[i][0] = (fmt == 81 ? alpha_value_signed : alpha_value)(blk[0], blk[1], alpha_index(blk, i));
        } else if (fmt <= 84) {                          // BC5
          for (int i = 0; i < 16; i++) {
            px[i][0] = (fmt == 84 ? alpha_value_signed : alpha_value)(blk[0], blk[1], alpha_index(blk, i));
            px[i][1] = (fmt == 84 ? alpha_value_signed : alpha_value)(blk[8], blk[9], alpha_index(blk + 8, i));
          }
        } else {                                         // BC7
          decode_bc7_block(blk, px);
        }

        for (int i = 0; i < 16; i++) {
          const uint32_t x = bx * 4 + (i % 4), y = by * 4 + (i / 4);
          if (x >= w || y >= h) continue;
          std::memcpy(dst + static_cast<size_t>(y) * pitch + x * bpp, px[i], bpp);
        }
      }
    }
    return true;
  }

} // namespace hpbc
