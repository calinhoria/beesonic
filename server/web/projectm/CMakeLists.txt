# projectM for the browser's visualizer: the release and checksum of tv/native/build-projectm.sh, without its patch.
# Built by build.sh here.
cmake_minimum_required(VERSION 3.22)
# projectM writes its version header from the top-level project.
project(beesonicprojectm VERSION 4.1.8 LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(ENABLE_PLAYLIST OFF CACHE BOOL "" FORCE)
set(ENABLE_SDL_UI OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
include(FetchContent)
FetchContent_Declare(projectm
  URL https://github.com/projectM-visualizer/projectm/releases/download/v4.1.8/libprojectM-4.1.8.tar.gz
  URL_HASH SHA256=f72135e8b8e5fd807f908537255b41ac7ba4830309265e830cb756535487239e)
FetchContent_MakeAvailable(projectm)

add_executable(projectm_web bridge.cpp)
target_link_libraries(projectm_web PRIVATE libprojectM::projectM)
target_link_options(projectm_web PRIVATE
  -sMODULARIZE=1 -sEXPORT_ES6=1 -sENVIRONMENT=web -sFILESYSTEM=0 -sALLOW_MEMORY_GROWTH=1
  -sMIN_WEBGL_VERSION=2 -sMAX_WEBGL_VERSION=2 -sFULL_ES3=1 -sNO_DISABLE_EXCEPTION_CATCHING
  -sEXPORTED_FUNCTIONS=_malloc,_free -sEXPORTED_RUNTIME_METHODS=stringToNewUTF8,UTF8ToString,HEAPF32)
