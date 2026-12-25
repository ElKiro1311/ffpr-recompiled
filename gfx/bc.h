// bc.h - CPU decompression of BCn texture blocks (BC1-BC7) to uncompressed formats.
//
// Used by hp_d3d11.cpp as a safety net: when the GPU has no textureCompressionBC,
// any BC texture the game still creates is stored uncompressed and decompressed
// here on creation, on update and on copies. No platform headers: this file is
// also compiled standalone by tools/test_bc.py on the host.
//
// DXGI format numbers follow dxgiformat.h. Targets (a TYPELESS source gives the
// TYPELESS target, so that views of either colour space can still be made):
//   BC1/BC2/BC3/BC7   -> R8G8B8A8      27 typeless, 28 unorm, 29 sRGB
//   BC4               -> R8            60 typeless, 61 unorm, 63 snorm
//   BC5               -> R8G8          48 typeless, 49 unorm, 51 snorm
//   BC6H              -> R16G16B16A16  9 typeless, 10 float (not decompressed yet)
#pragma once

#include <cstddef>
#include <cstdint>

namespace hpbc {

  // True if dxgi_format is a BCn format; on success *target gets the
  // uncompressed DXGI format above and *bpp its bytes per pixel.
  bool bc_target_format(uint32_t dxgi_format, uint32_t* target, uint32_t* bpp);

  bool is_bc_format(uint32_t dxgi_format);

  // Bytes occupied by one 4x4 block of the format (0 if not BC).
  uint32_t bc_block_bytes(uint32_t dxgi_format);

  // Decompress one mip level (width x height pixels) from BC data into dst with
  // the given row pitch in bytes. src_pitch is the distance between two rows of
  // blocks, 0 if they follow each other. Edge blocks are clipped to
  // width/height. Returns false on bad arguments or for BC6H.
  bool decompress_level(uint32_t dxgi_format, const uint8_t* src, uint32_t width,
                        uint32_t height, uint8_t* dst, uint32_t dst_pitch,
                        uint32_t src_pitch = 0);

} // namespace hpbc
