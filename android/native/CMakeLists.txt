# libmain.so (the Win64 runtime, the translator of jit/, the Direct3D 11 entry points and DXVK) and libSDL3.so, for arm64-v8a.
# Built with tools/build_android_win.sh; the results go to app/src/main/jniLibs.
cmake_minimum_required(VERSION 3.22)
project(ninahrecomp C CXX)
get_filename_component(ROOT ${CMAKE_CURRENT_SOURCE_DIR}/../.. ABSOLUTE)
set(DXVK_SOURCE "${ROOT}/build/dxvk-src" CACHE PATH "DXVK prepared by gfx/dxvk/prepare.py + shaders.py")
set(NINAH_JIT_LIB "${ROOT}/jit/target/aarch64-linux-android/release/libninahjit.a" CACHE FILEPATH "the translator, built by cargo")
# __FILE__ without the folders of the computer that builds
add_compile_options("-ffile-prefix-map=${ROOT}=." "-ffile-prefix-map=${DXVK_SOURCE}=dxvk")

# SDL3 (shared: SDLActivity loads libSDL3.so itself)
set(SDL_SHARED ON CACHE BOOL "" FORCE)
set(SDL_STATIC OFF CACHE BOOL "" FORCE)
set(SDL_TEST_LIBRARY OFF CACHE BOOL "" FORCE)
set(SDL_TESTS OFF CACHE BOOL "" FORCE)
set(SDL_EXAMPLES OFF CACHE BOOL "" FORCE)
add_subdirectory(${ROOT}/third_party/SDL3-3.2.12 sdl3)

# DXVK native 1.9.2b (d3d11 + dxgi), Android WSI
add_subdirectory(${ROOT}/gfx/dxvk dxvk)

set(ADRENO_DIR "")
if(EXISTS ${ROOT}/third_party/libadrenotools/CMakeLists.txt)
  set(ADRENO_DIR ${ROOT}/third_party/libadrenotools)
  add_subdirectory(${ADRENO_DIR} adrenotools)
endif()

file(GLOB RT_SOURCES CONFIGURE_DEPENDS ${ROOT}/runtime/src/*.c)
add_library(main SHARED ${CMAKE_CURRENT_SOURCE_DIR}/android_main.c ${CMAKE_CURRENT_SOURCE_DIR}/vk_driver.cpp ${RT_SOURCES} ${ROOT}/runtime/include/eh64.c
    ${ROOT}/gfx/hp_d3d11.cpp ${ROOT}/gfx/bc.cpp)
target_include_directories(main PRIVATE ${ROOT}/runtime/include ${ROOT}/runtime/src)
target_compile_definitions(main PRIVATE W64_LAZY_JIT=1)
# -fsigned-char: plain char is unsigned on arm64 but signed on the x86 host the runtime is developed on.
target_compile_options(main PRIVATE $<$<COMPILE_LANGUAGE:C>:-O2 -g -fwrapv -fno-strict-aliasing -ffp-contract=off -fsigned-char -Wno-unused-function>
    $<$<COMPILE_LANGUAGE:CXX>:-O2 -std=c++17 -w>)
target_link_libraries(main PRIVATE SDL3::SDL3-shared hp_dxvk vulkan log android jnigraphics mediandk m)
if(ADRENO_DIR)
  target_compile_definitions(main PRIVATE NINAH_ADRENOTOOLS=1)
  target_link_libraries(main PRIVATE adrenotools)
  target_link_options(main PRIVATE "-Wl,--exclude-libs,libadrenotools.a:liblinkernsbypass.a")
endif()
target_link_libraries(main PRIVATE "${NINAH_JIT_LIB}" dl)
target_link_options(main PRIVATE "-Wl,-z,max-page-size=16384")
set_target_properties(main PROPERTIES LINKER_LANGUAGE CXX)
