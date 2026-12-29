cmake_minimum_required(VERSION 3.5.0)
project(AuraLensVrRender)

set(NATIVERENDER_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})
include_directories(${NATIVERENDER_ROOT_PATH})

add_library(vr_render SHARED
    vr_renderer.cpp
    napi_init.cpp
)

target_link_libraries(vr_render PUBLIC
    EGL
    GLESv3
    ace_ndk.z
    ace_napi.z
    hilog_ndk.z
    native_window
    native_image
)
