// hp_why.h - what DXVK notes when it cannot give the game a Direct3D 11 device, so that the app can say why
// (gfx/hp_d3d11.cpp, runtime/src/failure.c). prepare.py puts the calls where DXVK decides, and makes the lists of what is
// missing from DXVK's own checks.
//
// HP_DXVK_LACKS=geometryShader,VK_KHR_swapchain: a test aid, the device reports exactly those features and extensions as absent.
#pragma once
#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>

extern "C" void hp_dxvk_failure(const char* facts) __attribute__((weak));

namespace dxvk {

  // facts: lines "name=value"
  inline void hpFailure(const std::string& facts) {
    if (hp_dxvk_failure)
      hp_dxvk_failure(facts.c_str());
  }

  inline std::string hpFact(const char* name, std::string value) {
    std::replace(value.begin(), value.end(), '\n', ' ');
    std::replace(value.begin(), value.end(), '\r', ' ');
    return std::string(name) + "=" + value + "\n";
  }

  inline std::string hpVersion(uint32_t v) {
    return std::to_string(v >> 22) + "." + std::to_string((v >> 12) & 0x3ff) + "." + std::to_string(v & 0xfff);
  }

  inline bool hpLacks(const char* name) {
    const char* list = std::getenv("HP_DXVK_LACKS");
    const size_t n = std::strlen(name);
    while (list && *list) {
      list += std::strspn(list, ", ");
      const size_t len = std::strcspn(list, ", ");
      if (len == n && !std::strncmp(list, name, n))
        return true;
      list += len;
    }
    return false;
  }

}
