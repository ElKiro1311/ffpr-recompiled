#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

#include "hp_pipecache_header.h"

static std::vector<uint8_t> make_header(
    uint32_t hdrSize,
    uint32_t hdrVer,
    uint32_t vendor,
    uint32_t device,
    const uint8_t uuid[16],
    size_t extraBytes = 0) {
  std::vector<uint8_t> buf(32 + extraBytes, 0x5A);
  std::memcpy(buf.data() + 0,  &hdrSize, 4);
  std::memcpy(buf.data() + 4,  &hdrVer,  4);
  std::memcpy(buf.data() + 8,  &vendor,  4);
  std::memcpy(buf.data() + 12, &device,  4);
  std::memcpy(buf.data() + 16, uuid,    16);
  return buf;
}

static void expect_ok(const char* name, const void* data, size_t sz,
                      uint32_t v, uint32_t d, const uint8_t uuid[16]) {
  const char* err = hp_validate_pipeline_cache_header(data, sz, v, d, uuid);
  if (err != nullptr) {
    std::fprintf(stderr, "FAIL [%s]: expected OK, got '%s'\n", name, err);
    std::abort();
  }
  std::printf("PASS [%s]\n", name);
}

static void expect_err(const char* name, const void* data, size_t sz,
                       uint32_t v, uint32_t d, const uint8_t uuid[16],
                       const char* substr) {
  const char* err = hp_validate_pipeline_cache_header(data, sz, v, d, uuid);
  if (err == nullptr || std::strstr(err, substr) == nullptr) {
    std::fprintf(stderr, "FAIL [%s]: expected error containing '%s', got '%s'\n",
                 name, substr, err ? err : "(null)");
    std::abort();
  }
  std::printf("PASS [%s] -> %s\n", name, err);
}

int main() {
  const uint32_t kVendor = 0x5143; // Qualcomm
  const uint32_t kDevice = 0x07400001;
  const uint8_t  kUuid[16] = {
    0x10, 0x21, 0x32, 0x43, 0x54, 0x65, 0x76, 0x87,
    0x98, 0xA9, 0xBA, 0xCB, 0xDC, 0xED, 0xFE, 0x0F
  };

  auto good32 = make_header(32, 1, kVendor, kDevice, kUuid, 0);
  expect_ok("valid 32B header", good32.data(), good32.size(), kVendor, kDevice, kUuid);

  auto goodExtra = make_header(32, 1, kVendor, kDevice, kUuid, 128);
  expect_ok("valid header with payload", goodExtra.data(), goodExtra.size(), kVendor, kDevice, kUuid);

  auto badHdrSmall = make_header(28, 1, kVendor, kDevice, kUuid, 16);
  expect_err("headerSize < 32", badHdrSmall.data(), badHdrSmall.size(), kVendor, kDevice, kUuid, "headerSize");

  auto badHdrBig = make_header(64, 1, kVendor, kDevice, kUuid, 8);
  expect_err("headerSize > file size", badHdrBig.data(), badHdrBig.size(), kVendor, kDevice, kUuid, "headerSize");

  auto badVer = make_header(32, 2, kVendor, kDevice, kUuid, 16);
  expect_err("headerVersion != 1", badVer.data(), badVer.size(), kVendor, kDevice, kUuid, "headerVersion");

  auto badVendor = make_header(32, 1, 0x1010, kDevice, kUuid, 16);
  expect_err("vendorID mismatch (other GPU)", badVendor.data(), badVendor.size(), kVendor, kDevice, kUuid, "vendorID");

  auto badDevice = make_header(32, 1, kVendor, kDevice + 1, kUuid, 16);
  expect_err("deviceID mismatch (other GPU)", badDevice.data(), badDevice.size(), kVendor, kDevice, kUuid, "deviceID");

  uint8_t otherUuid[16];
  std::memcpy(otherUuid, kUuid, 16);
  otherUuid[15] ^= 0x01;
  auto badUuid = make_header(32, 1, kVendor, kDevice, otherUuid, 16);
  expect_err("pipelineCacheUUID mismatch", badUuid.data(), badUuid.size(), kVendor, kDevice, kUuid, "UUID");

  expect_err("truncated 31 bytes", good32.data(), 31, kVendor, kDevice, kUuid, "truncated");
  expect_err("truncated 1 byte", good32.data(), 1, kVendor, kDevice, kUuid, "truncated");
  expect_err("empty 0 bytes", good32.data(), 0, kVendor, kDevice, kUuid, "empty");
  expect_err("null data pointer", nullptr, 64, kVendor, kDevice, kUuid, "empty");
  expect_err("null uuid pointer", good32.data(), good32.size(), kVendor, kDevice, nullptr, "UUID");

  std::printf("ALL pipeline cache header tests passed.\n");
  return 0;
}
