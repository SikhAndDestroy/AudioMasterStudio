cmake_minimum_required(VERSION 3.22.1)
project("audiomaster_dsp" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(audiomaster_dsp SHARED
    engine/OboeAudioEngine.cpp
    jni_bridge.cpp
)

target_include_directories(audiomaster_dsp PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    ${CMAKE_CURRENT_SOURCE_DIR}/dsp
    ${CMAKE_CURRENT_SOURCE_DIR}/engine
    ${CMAKE_CURRENT_SOURCE_DIR}/io
)

target_link_libraries(audiomaster_dsp
    oboe::oboe
    android
    log
)
