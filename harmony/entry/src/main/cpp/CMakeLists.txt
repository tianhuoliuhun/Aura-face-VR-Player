cmake_minimum_required(VERSION 3.5.0)
project(AuraLensVrRender)

set(NATIVERENDER_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})
include_directories(${NATIVERENDER_ROOT_PATH})

add_library(vr_render SHARED
    vr_renderer.cpp
    audio_mirror_player.cpp
    ffmpeg_fallback_player.cpp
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
    ohaudio
    native_media_avsource
    native_media_avdemuxer
    native_media_codecbase
    native_media_acodec
    native_media_core
)

# Optional LGPL-2.1 FFmpeg 9.0 software fallback (prebuilt from Sirius-Ji/ffmpeg-for-HarmonyOS v1.0.2)
set(FFMPEG_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ffmpeg")
set(FFMPEG_LIB_DIR "${FFMPEG_ROOT}/lib/${OHOS_ARCH}")
if(EXISTS "${FFMPEG_LIB_DIR}/libavcodec.so.63" AND EXISTS "${FFMPEG_LIB_DIR}/libavformat.so.63"
    AND EXISTS "${FFMPEG_LIB_DIR}/libavutil.so.61" AND EXISTS "${FFMPEG_ROOT}/include/libavcodec/avcodec.h")
    target_compile_definitions(vr_render PRIVATE AURA_HAS_FFMPEG=1)
    target_include_directories(vr_render PRIVATE "${FFMPEG_ROOT}/include")
    foreach(FF_LIB libavformat.so.63 libavcodec.so.63 libavutil.so.61 libswscale.so.10 libswresample.so.7)
        if(EXISTS "${FFMPEG_LIB_DIR}/${FF_LIB}")
            target_link_libraries(vr_render PUBLIC "${FFMPEG_LIB_DIR}/${FF_LIB}")
        endif()
    endforeach()
    message(STATUS "FFmpeg 9.0 LGPL-2.1 enabled for ${OHOS_ARCH}: ${FFMPEG_LIB_DIR}")
else()
    message(STATUS "FFmpeg software fallback not bundled for ${OHOS_ARCH} (system AVPlayer only)")
endif()

# TinyASR + tinylid Rust NAPI module (arm64-v8a links static libtinyasr.a; x86_64 builds stub)
add_library(tinyasr_napi SHARED
    tinyasr_napi.cpp
)
set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/tinyasr")
set(TINYASR_LIB "${TINYASR_ROOT}/lib/${OHOS_ARCH}/libtinyasr.a")
if(EXISTS "${TINYASR_LIB}" AND EXISTS "${TINYASR_ROOT}/include/tinyasr.h")
    target_compile_definitions(tinyasr_napi PRIVATE AURA_HAS_TINYASR=1)
    target_include_directories(tinyasr_napi PRIVATE "${TINYASR_ROOT}/include")
    target_link_libraries(tinyasr_napi PUBLIC
        "${TINYASR_LIB}"
        ace_napi.z
        hilog_ndk.z
        native_media_avsource
        native_media_avdemuxer
        native_media_codecbase
        native_media_acodec
        native_media_core
        z
        dl
        m
    )
    message(STATUS "TinyASR enabled for ${OHOS_ARCH}: ${TINYASR_LIB}")
else()
    target_link_libraries(tinyasr_napi PUBLIC
        ace_napi.z
        hilog_ndk.z
        native_media_avsource
        native_media_avdemuxer
        native_media_codecbase
        native_media_acodec
        native_media_core
        z
    )
    message(STATUS "TinyASR stub build for ${OHOS_ARCH} (no libtinyasr.a)")
endif()
