cmake_minimum_required(VERSION 3.22.1)
project(vicollm LANGUAGES C CXX)

if(NOT ANDROID OR NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "This local backend targets Android arm64-v8a")
endif()
if(NOT EXISTS "${VICO_LLAMA_SRC}/tools/server/server-context.h")
    message(FATAL_ERROR "Use build.ps1 to unpack the supported llama.cpp version")
endif()

set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_IS_DEV OFF CACHE BOOL "" FORCE)
foreach(flag LLAMA_BUILD_APP LLAMA_BUILD_UI LLAMA_USE_PREBUILT_UI LLAMA_BUILD_TESTS
             LLAMA_BUILD_EXAMPLES LLAMA_OPENSSL LLAMA_SUBPROCESS LLAMA_CONNECT
             GGML_NATIVE GGML_OPENMP GGML_LLAMAFILE GGML_RPC GGML_VULKAN
             GGML_BACKEND_DL GGML_CCACHE GGML_CPU_KLEIDIAI)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()

# ARM64 I8MM backend. Check the required instruction extensions in JNI before using ggml.
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm" CACHE STRING "" FORCE)
add_subdirectory("${VICO_LLAMA_SRC}" upstream EXCLUDE_FROM_ALL)

add_library(vicollm SHARED bridge.cpp)
target_include_directories(vicollm PRIVATE
    "${VICO_LLAMA_SRC}/tools/server"
    "${VICO_LLAMA_SRC}/tools/mtmd"
    "${VICO_LLAMA_SRC}")
target_link_libraries(vicollm PRIVATE server-context log)
set(accept_symbol "_Z21common_sampler_acceptP14common_samplerib")
target_compile_definitions(vicollm PRIVATE VICO_ACCEPT_SYMBOL="${accept_symbol}")
target_link_options(vicollm PRIVATE
    -Wl,--wrap=llama_model_load_from_file -Wl,--wrap=llama_process -Wl,--wrap=${accept_symbol}
    -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,--no-undefined
    -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
