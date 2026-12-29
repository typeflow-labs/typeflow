cmake_minimum_required(VERSION 3.22.1)
project("jni_neuralime" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(jni_neuralime SHARED neural_ime_jni_stub.cpp)
target_compile_options(jni_neuralime PRIVATE -O2 -fvisibility=hidden)

find_library(log-lib log)
target_link_libraries(jni_neuralime ${log-lib})
