# projectM as static libraries: the same release and checksum as tv/native/build-projectm.sh, without its patch, which
# is only for presets that show the song.
cmake_minimum_required(VERSION 3.22)
# projectM writes its version header from the top-level project.
project(beesonicprojectm VERSION 4.1.8 LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_PLAYLIST OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(CMAKE_ARCHIVE_OUTPUT_DIRECTORY ${CMAKE_BINARY_DIR}/lib)
include(FetchContent)
FetchContent_Declare(projectm
  URL https://github.com/projectM-visualizer/projectm/releases/download/v4.1.8/libprojectM-4.1.8.tar.gz
  URL_HASH SHA256=f72135e8b8e5fd807f908537255b41ac7ba4830309265e830cb756535487239e)
FetchContent_MakeAvailable(projectm)
