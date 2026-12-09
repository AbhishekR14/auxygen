cmake_minimum_required(VERSION 3.22.1)
project(auxygen LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(auxygen SHARED
    Engine.cpp
    Midi.cpp
    Mapping.cpp
    jni_bridge.cpp
)

target_compile_options(auxygen PRIVATE -O2 -ffast-math -fno-exceptions)

target_link_libraries(auxygen
    oboe::oboe
    amidi
    mediandk
    android
    log
)
