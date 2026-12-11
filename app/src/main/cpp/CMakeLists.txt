# Auto captions (owner, 11 Dec 2026): whisper.cpp speech-to-text on the phone, no server, no paid API.
# The whisper.cpp source is fetched at build time (pinned tag) and built into one library, libreelcut_whisper.so.
cmake_minimum_required(VERSION 3.22.1)
project(reelcut_whisper C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
if (ANDROID_ABI STREQUAL "arm64-v8a")
    # every phone we use (Snapdragon 778G and newer) has dot-product and half-float maths
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif ()

include(FetchContent)
FetchContent_Declare(whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.9.6.tar.gz)
FetchContent_MakeAvailable(whisper)

add_library(reelcut_whisper SHARED captions_jni.c)
target_compile_options(reelcut_whisper PRIVATE -O3)
find_library(LOG_LIB log)
target_link_libraries(reelcut_whisper whisper ${LOG_LIB})
