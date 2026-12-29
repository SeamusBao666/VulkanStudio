cmake_minimum_required(VERSION 3.22.1)
# r27c's newest native sysroot is API 35. Use its symbol set even on API 36.
# The minimum OS for installation remains 34 in the application manifest.
if(ANDROID_PLATFORM STREQUAL "android-36" OR ANDROID_PLATFORM STREQUAL "36")
    set(ANDROID_PLATFORM latest CACHE STRING "NDK sysroot" FORCE)
endif()
project(VicoFun LANGUAGES CXX)
add_library(studio_terminal SHARED terminal.cpp)
target_compile_features(studio_terminal PRIVATE cxx_std_17)
target_compile_options(studio_terminal PRIVATE -fvisibility=hidden)
target_link_options(studio_terminal PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")

get_filename_component(STUDIO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../.." ABSOLUTE)
add_library(native_runner SHARED native_runner.cpp)
target_include_directories(native_runner PRIVATE "../assets/toolchain")
target_compile_features(native_runner PRIVATE cxx_std_17)
target_compile_options(native_runner PRIVATE -fvisibility=hidden)
target_link_libraries(native_runner PRIVATE android dl log)
target_link_options(native_runner PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
add_library(studio SHARED capabilities.cpp native_glsl.cpp)
target_compile_features(studio PRIVATE cxx_std_17)
target_compile_options(studio PRIVATE -Wall -Wextra -Wno-missing-field-initializers)
target_compile_definitions(studio PRIVATE VK_USE_PLATFORM_ANDROID_KHR)
set(SHADERC "${CMAKE_ANDROID_NDK}/sources/third_party/shaderc")
set(SPVTOOLS "${SHADERC}/third_party/spirv-tools")
set(STUDIO_OPENXR_HEADERS "${STUDIO_ROOT}/app/build/generated/openxr" CACHE PATH "Extracted OpenXR headers")
target_include_directories(studio SYSTEM PRIVATE
    "${STUDIO_OPENXR_HEADERS}"
    "${SHADERC}/libshaderc/include"
    "${SPVTOOLS}/include"
    "${SPVTOOLS}/external/spirv-headers/include")
target_link_libraries(studio PRIVATE
    "${STUDIO_ROOT}/app/build/shaderc/libs/c++_static/${ANDROID_ABI}/libshaderc.a"
    android vulkan log atomic dl)
target_link_options(studio PRIVATE "-Wl,--exclude-libs,libshaderc.a")
target_link_options(studio PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
