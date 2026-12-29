cmake_minimum_required(VERSION 3.21)
project(AuraLensWindows VERSION 0.2.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.5 REQUIRED COMPONENTS
    Core
    Gui
    Widgets
    Network
    OpenGL
    Qml
    Quick
    QuickControls2
)

qt_standard_project_setup(REQUIRES 6.5)

qt_add_executable(AuraLensWindows
    WIN32
    assets/app.rc
    src/main.cpp
    src/PlayerController.h
    src/PlayerController.cpp
    src/MpvVrItem.h
    src/MpvVrItem.cpp
    src/TinyAsrEngine.h
    src/TinyAsrEngine.cpp
    src/SubtitleTranslator.h
    src/SubtitleTranslator.cpp
    src/AnalyticsProbe.h
    src/AnalyticsProbe.cpp
    src/WebVideoSniffer.h
    src/WebVideoSniffer.cpp
    src/WebBrowserWindow.h
    src/WebBrowserWindow.cpp
)

qt_add_qml_module(AuraLensWindows
    URI AuraLens
    VERSION 1.0
    QML_FILES
        qml/Main.qml
        qml/GlassPanel.qml
        qml/GlassButton.qml
        qml/GlassSlider.qml
        qml/InspectorDrawer.qml
    RESOURCES
        assets/app_icon.png
)

target_link_libraries(AuraLensWindows PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::Widgets
    Qt6::Network
    Qt6::OpenGL
    Qt6::Qml
    Qt6::Quick
    Qt6::QuickControls2
)

if(WIN32)
    target_link_libraries(AuraLensWindows PRIVATE dwmapi opengl32 ole32 z)
endif()

# Microsoft Edge WebView2 (Windows native browser engine, ~160 KB loader DLL)
set(WEBVIEW2_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/webview2/build/native")
if(EXISTS "${WEBVIEW2_ROOT}/include/WebView2.h")
    target_compile_definitions(AuraLensWindows PRIVATE AURA_HAS_WEBVIEW2=1)
    target_include_directories(AuraLensWindows PRIVATE "${WEBVIEW2_ROOT}/include")
    if(EXISTS "${WEBVIEW2_ROOT}/x64/WebView2Loader.dll")
        add_custom_command(TARGET AuraLensWindows POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E copy_if_different
                "${WEBVIEW2_ROOT}/x64/WebView2Loader.dll"
                "$<TARGET_FILE_DIR:AuraLensWindows>/WebView2Loader.dll"
        )
    endif()
    message(STATUS "WebView2 enabled from ${WEBVIEW2_ROOT}")
endif()

# libmpv (Windows x86_64)
set(MPV_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/mpv")
if(EXISTS "${MPV_ROOT}/include/mpv/client.h" AND EXISTS "${MPV_ROOT}/libmpv.dll.a")
    target_compile_definitions(AuraLensWindows PRIVATE AURA_HAS_LIBMPV=1)
    target_include_directories(AuraLensWindows PRIVATE "${MPV_ROOT}/include")
    target_link_libraries(AuraLensWindows PRIVATE "${MPV_ROOT}/libmpv.dll.a")
    if(EXISTS "${MPV_ROOT}/libmpv-2.dll")
        add_custom_command(TARGET AuraLensWindows POST_BUILD
            COMMAND ${CMAKE_COMMAND} -E copy_if_different
                "${MPV_ROOT}/libmpv-2.dll"
                "$<TARGET_FILE_DIR:AuraLensWindows>/libmpv-2.dll"
        )
    endif()
    message(STATUS "libmpv enabled from ${MPV_ROOT}")
endif()

# TinyASR Windows static library (Rust x86_64-pc-windows-gnu)
set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/third_party/tinyasr")
if(EXISTS "${TINYASR_ROOT}/include/tinyasr.h" AND EXISTS "${TINYASR_ROOT}/lib/libtinyasr.a")
    target_compile_definitions(AuraLensWindows PRIVATE AURA_HAS_TINYASR=1)
    target_include_directories(AuraLensWindows PRIVATE "${TINYASR_ROOT}/include")
    target_link_libraries(AuraLensWindows PRIVATE
        "${TINYASR_ROOT}/lib/libtinyasr.a"
        ws2_32
        userenv
        ntdll
        bcrypt
    )
    message(STATUS "TinyASR static library enabled from ${TINYASR_ROOT}")
endif()

# Optional build-time GA4 Measurement Protocol probe (never commit secrets)
set(AURA_GA4_MEASUREMENT_ID "" CACHE STRING "GA4 Measurement ID (e.g. G-XXXXXXXXXX)")
set(AURA_GA4_API_SECRET "" CACHE STRING "GA4 Measurement Protocol API Secret")
if(NOT AURA_GA4_MEASUREMENT_ID STREQUAL "")
    target_compile_definitions(AuraLensWindows PRIVATE AURA_GA4_MEASUREMENT_ID="${AURA_GA4_MEASUREMENT_ID}")
endif()
if(NOT AURA_GA4_API_SECRET STREQUAL "")
    target_compile_definitions(AuraLensWindows PRIVATE AURA_GA4_API_SECRET="${AURA_GA4_API_SECRET}")
endif()
