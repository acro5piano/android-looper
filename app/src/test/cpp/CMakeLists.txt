# Host build of the native audio core for unit tests (not used by the APK).
cmake_minimum_required(VERSION 3.22.1)
project(looper_host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(MAIN_CPP ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

add_library(looper_core STATIC
    ${MAIN_CPP}/core/LooperCore.cpp
    ${MAIN_CPP}/core/EngineBase.cpp
    ${MAIN_CPP}/core/Wav.cpp
    OfflineEngine.cpp)
target_compile_options(looper_core PRIVATE -Wall -Wextra -O2)

add_executable(looper_core_tests core_tests.cpp)
target_link_libraries(looper_core_tests looper_core)

add_library(looper_host SHARED ${MAIN_CPP}/jni/jni_bridge.cpp host_hooks.cpp)
target_include_directories(looper_host PRIVATE ${JAVA_HOME_DIR}/include ${JAVA_HOME_DIR}/include/linux)
target_link_libraries(looper_host looper_core)
