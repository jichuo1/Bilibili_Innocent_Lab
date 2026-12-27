cmake_minimum_required(VERSION 3.31)
project(bilab_plugin_visual_sr_cls LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Standalone C++17 + ARM NEON scene classifier kernels shipped inside official plugin visual-sr-cls.
add_library(bil_visual_sr_cls SHARED visual_sr_cls_jni.cpp)
target_compile_options(bil_visual_sr_cls PRIVATE
    -Wall -Wextra -Werror -fvisibility=hidden
    -fno-exceptions -fno-rtti -ffunction-sections -fdata-sections
    $<$<NOT:$<CONFIG:Debug>>:-O3>)
target_link_options(bil_visual_sr_cls PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
    "-Wl,--icf=safe"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/bil_visual_sr_cls.map")
set_property(TARGET bil_visual_sr_cls APPEND PROPERTY LINK_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/bil_visual_sr_cls.map")
