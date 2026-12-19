cmake_minimum_required(VERSION 3.22.1)
project(auxygen LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

# SoundTouch (LGPL-2.1, vendored unmodified): key lock now, BPM detection in Phase 3.
file(GLOB SOUNDTOUCH_SOURCES third_party/soundtouch/source/*.cpp)
add_library(soundtouch STATIC ${SOUNDTOUCH_SOURCES})
target_include_directories(soundtouch PUBLIC third_party/soundtouch/include)
target_compile_definitions(soundtouch PUBLIC ST_NO_EXCEPTION_HANDLING=1)
target_compile_options(soundtouch PRIVATE -O3 -fno-exceptions -w)

add_library(auxygen SHARED
    Engine.cpp
    Midi.cpp
    Mapping.cpp
    Deck.cpp
    EngineCore.cpp
    DjEngine.cpp
    Decoder.cpp
    Resampler.cpp
    jni_bridge.cpp
)

target_compile_options(auxygen PRIVATE -O3 -ffast-math -fno-exceptions)

target_link_libraries(auxygen
    soundtouch
    oboe::oboe
    amidi
    mediandk
    android
    log
)
