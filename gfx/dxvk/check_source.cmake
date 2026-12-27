# Stops when the DXVK source in DXVK_SOURCE is stale: prepared by another prepare.py, or without this hp_pipecache_header.h.
# Included by CMakeLists.txt; tools/test_dxvk_stamp.sh runs it on its own with cmake -P.
file(SHA256 "${CMAKE_CURRENT_LIST_DIR}/prepare.py" WANT_SHA)
file(READ "${DXVK_SOURCE}/PREPARE_SHA256" HAVE_SHA)
string(STRIP "${HAVE_SHA}" HAVE_SHA)
file(SHA256 "${CMAKE_CURRENT_LIST_DIR}/hp_pipecache_header.h" WANT_HEADER_SHA)
set(HAVE_HEADER_SHA "")
if(EXISTS "${DXVK_SOURCE}/src/dxvk/hp_pipecache_header.h")
  file(SHA256 "${DXVK_SOURCE}/src/dxvk/hp_pipecache_header.h" HAVE_HEADER_SHA)
endif()
if(NOT WANT_SHA STREQUAL HAVE_SHA OR NOT WANT_HEADER_SHA STREQUAL HAVE_HEADER_SHA)
  message(FATAL_ERROR "DXVK source is stale: rerun gfx/dxvk/prepare.py")
endif()
