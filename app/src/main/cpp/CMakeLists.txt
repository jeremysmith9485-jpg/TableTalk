cmake_minimum_required(VERSION 3.22.1)

project("tabletalk_audio")

add_library(
    tabletalk_audio
    SHARED
    TableTalkDsp.cpp
    OboeAudioEngine.cpp
    jni_bridge.cpp
)

find_package(oboe REQUIRED CONFIG)
find_library(log-lib log)

target_link_options(tabletalk_audio PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(
    tabletalk_audio
    oboe::oboe
    ${log-lib}
)
