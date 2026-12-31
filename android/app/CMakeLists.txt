
cmake_minimum_required(VERSION 3.22)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
set(ZEROFG_PREBUILT_SHADERS "ON" CACHE STRING "Use ZeroFG prebuilt SPIR-V shaders" FORCE)
if(EXISTS "${CMAKE_SYSROOT}/usr/include/vulkan/vulkan.h")
        set(ZEROFG_VULKAN_HEADERS_DIR "${CMAKE_SYSROOT}/usr/include" CACHE PATH "NDK Vulkan headers" FORCE)
endif()
FetchContent_Declare(
        zerofg
        GIT_REPOSITORY https://github.com/ZeroFGLabs/ZeroFG.git
        GIT_TAG v1.3.0
        GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(zerofg)

add_library(chiaki-jni SHARED
        src/main/cpp/chiaki-jni.c
        src/main/cpp/log.h
        src/main/cpp/log.c
        src/main/cpp/video-decoder.h
        src/main/cpp/video-decoder.c
        src/main/cpp/audio-decoder.h
        src/main/cpp/audio-decoder.c
        src/main/cpp/audio-output.h
        src/main/cpp/audio-output.cpp
        src/main/cpp/circular-fifo.hpp
        src/main/cpp/zerofg-shaders.h
        src/main/cpp/zerofg-renderer.cpp
        src/main/cpp/frame-extrapolate-jni.c)
target_compile_definitions(chiaki-jni PRIVATE VK_USE_PLATFORM_ANDROID_KHR)
target_link_libraries(chiaki-jni chiaki-lib zerofg::zerofg)

find_library(ANDROID_LIB_LOG log)
find_library(ANDROID_LIB_MEDIANDK mediandk)
find_library(ANDROID_LIB_ANDROID android)
find_library(ANDROID_LIB_EGL EGL)
find_library(ANDROID_LIB_GLESV2 GLESv2)
target_link_libraries(chiaki-jni "${ANDROID_LIB_LOG}" "${ANDROID_LIB_MEDIANDK}" "${ANDROID_LIB_ANDROID}" "${ANDROID_LIB_EGL}" "${ANDROID_LIB_GLESV2}")

find_package (oboe REQUIRED CONFIG)
target_link_libraries(chiaki-jni oboe::oboe)