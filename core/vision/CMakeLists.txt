cmake_minimum_required(VERSION 3.16)

project(tabletalk_vision_core LANGUAGES CXX)

if(CMAKE_CURRENT_SOURCE_DIR STREQUAL CMAKE_SOURCE_DIR)
    option(TABLETALK_VISION_BUILD_TESTS "Build standalone C++ vision tests" ON)
else()
    option(TABLETALK_VISION_BUILD_TESTS "Build standalone C++ vision tests" OFF)
endif()

add_library(
    tabletalk_vision_core
    STATIC
    PerspectiveWarp.cpp
    PerspectiveWarp.h
)

target_compile_features(tabletalk_vision_core PUBLIC cxx_std_17)
target_include_directories(tabletalk_vision_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})

if(MSVC)
    target_compile_options(tabletalk_vision_core PRIVATE /O2)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "AMD64|x86_64")
        target_compile_options(tabletalk_vision_core PRIVATE /arch:AVX2)
    endif()
else()
    target_compile_options(tabletalk_vision_core PRIVATE -O3)
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "AMD64|x86_64")
        target_compile_options(tabletalk_vision_core PRIVATE -mavx2 -mfma)
    endif()
endif()

if(TABLETALK_VISION_BUILD_TESTS)
    enable_testing()
    add_executable(tabletalk_vision_test tests/vision_core_test.cpp)
    target_link_libraries(tabletalk_vision_test PRIVATE tabletalk_vision_core)
    add_test(NAME tabletalk_vision_test COMMAND tabletalk_vision_test)
endif()
