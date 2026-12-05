cmake_minimum_required(VERSION 3.20)
project(tabletalk_desktop_audio LANGUAGES CXX)

if (MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(JNI QUIET)
if (NOT JNI_FOUND AND DEFINED ENV{JAVA_HOME})
    set(_jni_root "$ENV{JAVA_HOME}/include")
    if (EXISTS "${_jni_root}/jni.h")
        if (WIN32)
            set(JNI_INCLUDE_DIRS "${_jni_root}" "${_jni_root}/win32")
        elseif (APPLE)
            set(JNI_INCLUDE_DIRS "${_jni_root}" "${_jni_root}/darwin")
        else()
            set(JNI_INCLUDE_DIRS "${_jni_root}" "${_jni_root}/linux")
        endif()
        set(JNI_FOUND TRUE)
    endif()
endif()
if (NOT JNI_FOUND)
    find_package(JNI REQUIRED)
endif()

get_filename_component(TABLETALK_DSP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../core/dsp" ABSOLUTE)
get_filename_component(TABLETALK_VISION_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../core/vision" ABSOLUTE)

set(DESKTOP_SOURCES
    desktop_jni.cpp
)

if (WIN32)
    list(APPEND DESKTOP_SOURCES win/WasapiAsioEngine.cpp)
elseif (UNIX AND NOT APPLE)
    list(APPEND DESKTOP_SOURCES linux/PipeWireAlsaEngine.cpp)
endif()

add_library(tabletalk_desktop_audio SHARED
    ${DESKTOP_SOURCES}
    "${TABLETALK_DSP_DIR}/TableTalkDsp.cpp"
    "${TABLETALK_DSP_DIR}/TableTalkAec.cpp"
    "${TABLETALK_VISION_DIR}/PerspectiveWarp.cpp"
)

target_include_directories(tabletalk_desktop_audio PRIVATE
    "${CMAKE_CURRENT_SOURCE_DIR}"
    "${TABLETALK_DSP_DIR}"
    "${TABLETALK_VISION_DIR}"
    ${JNI_INCLUDE_DIRS}
)

if (WIN32)
    set_target_properties(tabletalk_desktop_audio PROPERTIES PREFIX "")
    if (MSVC)
        target_compile_options(tabletalk_desktop_audio PRIVATE /MT /O2 /arch:AVX2 /EHsc /W3)
    else()
        target_compile_options(tabletalk_desktop_audio PRIVATE -O3 -mavx2 -mfma)
        target_link_options(tabletalk_desktop_audio PRIVATE -static -static-libgcc -static-libstdc++)
    endif()
    target_link_libraries(tabletalk_desktop_audio PRIVATE ole32 mmdevapi avrt ksuser advapi32)
elseif (UNIX AND NOT APPLE)
    find_package(Threads REQUIRED)
    target_link_libraries(tabletalk_desktop_audio PRIVATE Threads::Threads dl)
    if (CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64|AMD64")
        target_compile_options(tabletalk_desktop_audio PRIVATE -O3 -march=x86-64-v3 -mfma -fPIC)
    elseif (CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
        target_compile_options(tabletalk_desktop_audio PRIVATE -O3 -march=armv8.2-a+fp16+dotprod -fPIC)
    endif()
    find_package(PkgConfig QUIET)
    if (PkgConfig_FOUND)
        pkg_check_modules(ALSA alsa)
        if (ALSA_FOUND)
            target_compile_definitions(tabletalk_desktop_audio PRIVATE TABLETALK_HAVE_ALSA=1)
            target_include_directories(tabletalk_desktop_audio PRIVATE ${ALSA_INCLUDE_DIRS})
            target_link_libraries(tabletalk_desktop_audio PRIVATE ${ALSA_LIBRARIES})
        endif()
        pkg_check_modules(PIPEWIRE libpipewire-0.3)
        if (PIPEWIRE_FOUND)
            target_compile_definitions(tabletalk_desktop_audio PRIVATE TABLETALK_HAVE_PIPEWIRE=1)
            target_include_directories(tabletalk_desktop_audio PRIVATE ${PIPEWIRE_INCLUDE_DIRS})
            target_link_libraries(tabletalk_desktop_audio PRIVATE ${PIPEWIRE_LIBRARIES})
        endif()
        pkg_check_modules(DBUS dbus-1)
        if (DBUS_FOUND)
            target_compile_definitions(tabletalk_desktop_audio PRIVATE TABLETALK_HAVE_DBUS=1)
            target_include_directories(tabletalk_desktop_audio PRIVATE ${DBUS_INCLUDE_DIRS})
            target_link_libraries(tabletalk_desktop_audio PRIVATE ${DBUS_LIBRARIES})
        endif()
    endif()
endif()
