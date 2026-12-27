cmake_minimum_required(VERSION 3.18)
project(droidnormalizer C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_C_STANDARD 11)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()
# Encoding is unusably slow without optimisation, so debug builds get it too.
add_compile_options(-O3 -fvisibility=hidden)

file(GLOB LAME_SRC third_party/lame/*.c)
add_library(dncore STATIC ${LAME_SRC}
  third_party/ebur128/ebur128.c third_party/ebur128/ebur128/once.pthread.c
  minimp3_impl.c tags.cpp dn_core.cpp)
target_compile_definitions(dncore PRIVATE HAVE_CONFIG_H NDEBUG _GNU_SOURCE)
target_include_directories(dncore PUBLIC . PRIVATE
  third_party/lame third_party/minimp3 third_party/ebur128 third_party/ebur128/queue)
set_source_files_properties(${LAME_SRC} third_party/ebur128/ebur128.c PROPERTIES COMPILE_OPTIONS "-w")
set(THREADS_PREFER_PTHREAD_FLAG ON)
find_package(Threads REQUIRED)
target_link_libraries(dncore PUBLIC m Threads::Threads)

if(ANDROID)
  add_library(droidnormalizer SHARED jni.cpp)
  target_link_libraries(droidnormalizer PRIVATE dncore log)
  target_link_options(droidnormalizer PRIVATE -Wl,-z,max-page-size=16384)
else()
  add_executable(dn_cli test/dn_cli.cpp)
  target_link_libraries(dn_cli PRIVATE dncore)
endif()
