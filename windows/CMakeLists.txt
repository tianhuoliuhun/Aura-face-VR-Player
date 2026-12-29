cmake_minimum_required(VERSION 3.21)
project(AuraLensWindows VERSION 0.1.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.5 REQUIRED COMPONENTS
    Core
    Gui
    Qml
    Quick
    QuickControls2
    Multimedia
)

qt_standard_project_setup(REQUIRES 6.5)

option(WITH_LIBMPV "Link against libmpv for 8K/HDR/AV1/network streaming" OFF)

qt_add_executable(AuraLensWindows
    WIN32
    src/main.cpp
    src/PlayerController.h
    src/PlayerController.cpp
)

qt_add_qml_module(AuraLensWindows
    URI AuraLens
    VERSION 1.0
    QML_FILES
        qml/Main.qml
        qml/GlassPanel.qml
        qml/InspectorDrawer.qml
)

target_link_libraries(AuraLensWindows PRIVATE
    Qt6::Core
    Qt6::Gui
    Qt6::Qml
    Qt6::Quick
    Qt6::QuickControls2
    Qt6::Multimedia
)

if(WIN32)
    target_link_libraries(AuraLensWindows PRIVATE dwmapi)
endif()

if(WITH_LIBMPV)
    find_path(MPV_INCLUDE_DIR mpv/client.h)
    find_library(MPV_LIBRARY NAMES mpv libmpv)
    if(MPV_INCLUDE_DIR AND MPV_LIBRARY)
        target_compile_definitions(AuraLensWindows PRIVATE AURA_HAS_LIBMPV=1)
        target_include_directories(AuraLensWindows PRIVATE ${MPV_INCLUDE_DIR})
        target_link_libraries(AuraLensWindows PRIVATE ${MPV_LIBRARY})
        message(STATUS "libmpv enabled: ${MPV_LIBRARY}")
    else()
        message(WARNING "WITH_LIBMPV=ON but libmpv headers/lib not found; falling back to Qt Multimedia.")
    endif()
endif()
