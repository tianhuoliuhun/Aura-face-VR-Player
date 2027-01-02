cmake_minimum_required(VERSION 3.5.0)
project(AuraLensVrRender)

set(NATIVERENDER_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})
include_directories(${NATIVERENDER_ROOT_PATH})

add_library(vr_render SHARED
    vr_renderer.cpp
    audio_mirror_player.cpp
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

# Local LLM (llama.cpp CPU) N-API module for offline subtitle translation
add_library(llm_napi SHARED
    llm_napi.cpp
)
set(LLAMA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama")
set(LLAMA_PREBUILT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../libs/${OHOS_ARCH}")
if(EXISTS "${LLAMA_PREBUILT_DIR}/libllama.so" AND EXISTS "${LLAMA_ROOT}/include/llama.h")
    target_compile_definitions(llm_napi PRIVATE AURA_HAS_LLAMA=1)
    target_include_directories(llm_napi PRIVATE "${LLAMA_ROOT}/include")
    target_link_directories(llm_napi PRIVATE "${LLAMA_PREBUILT_DIR}")
    target_link_libraries(llm_napi PUBLIC
        llama
        ace_napi.z
        hilog_ndk.z
        dl
        m
    )
    message(STATUS "Local LLM (llama.cpp) enabled for ${OHOS_ARCH}: ${LLAMA_PREBUILT_DIR}")
else()
    target_link_libraries(llm_napi PUBLIC
        ace_napi.z
        hilog_ndk.z
        dl
        m
    )
    message(STATUS "Local LLM stub build for ${OHOS_ARCH} (no libllama.so / headers)")
endif()
