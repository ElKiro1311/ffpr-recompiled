#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>

// Validates a Vulkan VkPipelineCacheHeaderVersionOne blob against the active device.
// Returns nullptr if valid, or a short static reason string if it must be ignored.
inline const char* hp_validate_pipeline_cache_header(
    const void*   data,
    size_t        size,
    uint32_t      vendorId,
    uint32_t      deviceId,
    const uint8_t uuid[16]) {
  static constexpr size_t   kHeaderSize = 32;     // sizeof(VkPipelineCacheHeaderVersionOne)
  static constexpr uint32_t kHeaderVersionOne = 1; // VK_PIPELINE_CACHE_HEADER_VERSION_ONE
  if (!data || size == 0)
    return "empty file";
  if (size < kHeaderSize)
    return "truncated header";
  const auto* bytes = static_cast<const uint8_t*>(data);
  uint32_t hdrSize = 0, hdrVer = 0, fileVendor = 0, fileDevice = 0;
  std::memcpy(&hdrSize,    bytes + 0,  4);
  std::memcpy(&hdrVer,     bytes + 4,  4);
  std::memcpy(&fileVendor, bytes + 8,  4);
  std::memcpy(&fileDevice, bytes + 12, 4);
  if (hdrSize < kHeaderSize || hdrSize > size)
    return "invalid headerSize";
  if (hdrVer != kHeaderVersionOne)
    return "invalid headerVersion";
  if (fileVendor != vendorId)
    return "vendorID mismatch";
  if (fileDevice != deviceId)
    return "deviceID mismatch";
  if (!uuid || std::memcmp(bytes + 16, uuid, 16) != 0)
    return "pipelineCacheUUID mismatch";
  return nullptr;
}
