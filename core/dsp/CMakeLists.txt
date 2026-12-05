cmake_minimum_required(VERSION 3.16)

project(tabletalk_dsp_core LANGUAGES CXX)

if(CMAKE_CURRENT_SOURCE_DIR STREQUAL CMAKE_SOURCE_DIR)
    option(TABLETALK_DSP_BUILD_TESTS "Build standalone C++ DSP tests" ON)
else()
    option(TABLETALK_DSP_BUILD_TESTS "Build standalone C++ DSP tests" OFF)
endif()

add_library(
    tabletalk_dsp_core
    STATIC
    TableTalkDsp.cpp
    TableTalkDsp.h
    TableTalkAec.cpp
    TableTalkAec.h
    TableTalkSimd.h
)

target_compile_features(tabletalk_dsp_core PUBLIC cxx_std_17)
target_include_directories(tabletalk_dsp_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})

if(MSVC)
    target_compile_options(tabletalk_dsp_core PRIVATE /O2)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "AMD64|x86_64")
        target_compile_options(tabletalk_dsp_core PRIVATE /arch:AVX2)
    endif()
else()
    target_compile_options(tabletalk_dsp_core PRIVATE -O3)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "AMD64|x86_64")
        target_compile_options(tabletalk_dsp_core PRIVATE -mavx2 -mfma)
    endif()
endif()

if(TABLETALK_DSP_BUILD_TESTS)
    enable_testing()
    add_executable(tabletalk_dsp_test tests/dsp_core_test.cpp)
    target_link_libraries(tabletalk_dsp_test PRIVATE tabletalk_dsp_core)
    add_test(NAME tabletalk_dsp_test COMMAND tabletalk_dsp_test)
endif()
