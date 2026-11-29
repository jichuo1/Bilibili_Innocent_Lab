cmake_minimum_required(VERSION 3.31)
project(bilab_plugin_frame_rife LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Compile the optional Qualcomm block-match estimator from the pinned 1.2.2 source jar.
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${BIL_MEDIA_SOURCE_ARCHIVE}")
file(SHA256 "${BIL_MEDIA_SOURCE_ARCHIVE}" media_sources_sha)
if(NOT media_sources_sha STREQUAL "966b20339632e9a63c69f80a5023897796e14302763bdd15346cecd1b57c1a19")
    message(FATAL_ERROR "Unexpected MeguvizMedia source archive for QCOM motion")
endif()
set(qcom_source "source/MeguvizMedia/src/android/qcom_motion")
file(ARCHIVE_EXTRACT INPUT "${BIL_MEDIA_SOURCE_ARCHIVE}"
    DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/media" PATTERNS "${qcom_source}/*")
set(MGM_WITH_QCOM_MOTION ON)
add_subdirectory("${CMAKE_CURRENT_BINARY_DIR}/media/${qcom_source}" qcom)
set_target_properties(meguviz_qcom_motion PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
foreach(target meguviz_qcom_motion_core meguviz_qcom_motion)
    target_compile_options(${target} PRIVATE "$<$<CONFIG:Debug>:-O2>")
endforeach()
target_link_options(meguviz_qcom_motion PRIVATE "LINKER:-z,max-page-size=16384")

# Query the decoder's existing window and Vulkan device capabilities without acquiring a second producer.
add_library(bil_frame_window SHARED frame_window.cpp)
target_compile_definitions(bil_frame_window PRIVATE VK_USE_PLATFORM_ANDROID_KHR VK_NO_PROTOTYPES)
target_link_libraries(bil_frame_window PRIVATE android dl)
target_compile_options(bil_frame_window PRIVATE
    -Wall -Wextra -Werror -fvisibility=hidden
    -ffunction-sections -fdata-sections -fno-exceptions -fno-rtti)
target_link_options(bil_frame_window PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
    "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/bil_frame_window.map")
set_property(TARGET bil_frame_window APPEND PROPERTY LINK_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/bil_frame_window.map")
