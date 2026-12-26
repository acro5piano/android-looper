cmake_minimum_required(VERSION 3.22.1)
project(looper LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(looper SHARED
    core/LooperCore.cpp
    core/EngineBase.cpp
    core/Wav.cpp
    android/OboeEngine.cpp
    jni/jni_bridge.cpp)

target_compile_options(looper PRIVATE -Wall -Wextra -O2)
target_link_libraries(looper oboe::oboe log)
