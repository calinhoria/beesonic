# libbeesonicviz.so: projectM, linked in statically, and the app's JNI bridge (viz.cpp). Built by build-projectm.sh, not by Gradle.
cmake_minimum_required(VERSION 3.22)
# projectM writes its version header from the top-level project: ours carries the version of the projectM it builds.
project(beesonicviz VERSION 4.1.8 LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# projectM, from the release tarball build-projectm.sh unpacks: static, without its playlist library or the install step.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_PLAYLIST OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory(${PROJECTM_SRC} projectm EXCLUDE_FROM_ALL)

add_library(beesonicviz SHARED viz.cpp)
target_link_libraries(beesonicviz PRIVATE libprojectM::projectM log)
# Only the JNI functions leave the library; everything of projectM stays inside it.
set_target_properties(beesonicviz PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN ON)
target_link_options(beesonicviz PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections -Wl,-z,max-page-size=16384)
