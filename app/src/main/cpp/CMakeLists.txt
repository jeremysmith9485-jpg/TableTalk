cmake_minimum_required(VERSION 3.22.1)

project("tabletalk_audio")

add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../core/dsp tabletalk_dsp_core_build)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../core/vision tabletalk_vision_core_build)

add_library(
    tabletalk_audio
    SHARED
    OboeAudioEngine.cpp
    jni_bridge.cpp
)

find_package(oboe REQUIRED CONFIG)
find_library(log-lib log)

target_link_options(tabletalk_audio PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(
    tabletalk_audio
    tabletalk_dsp_core
    tabletalk_vision_core
    oboe::oboe
    ${log-lib}
)
