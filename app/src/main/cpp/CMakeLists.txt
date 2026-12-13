# PokerSI's bridge to llama.cpp. The submodule is the andriydruk/llama.cpp-android
# fork that LM Playground uses: upstream llama.cpp plus "fd:N" paths in ggml_fopen
# and llama-mmap, so a GGUF picked through Android's Storage Access Framework
# (which has no filesystem path) loads straight from its file descriptor.
cmake_minimum_required(VERSION 3.31)

project("pokersi")

# Per-ABI performance flags (must be set before add_subdirectory).
# Arm KleidiAI enables hand-tuned SME/i8mm/dotprod quantized matmul kernels
# on ARMv8.2+/ARMv9 Android phones (same configuration as LM Playground).
if(DEFINED ANDROID_ABI)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_CPU_KLEIDIAI ON)
        set(GGML_OPENMP OFF)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_CPU_KLEIDIAI OFF)
        set(GGML_OPENMP OFF)
    endif()
endif()

add_subdirectory(llama.cpp)

add_library(${CMAKE_PROJECT_NAME} SHARED pokersi-jni.cpp)

target_link_libraries(${CMAKE_PROJECT_NAME}
        llama-common
        llama
        android
        log)
