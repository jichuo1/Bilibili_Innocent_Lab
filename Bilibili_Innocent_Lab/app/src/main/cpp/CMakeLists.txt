cmake_minimum_required(VERSION 3.31)
project(innocent_lab_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Rust 只生成静态库，最终 JNI 共享库由 Android 工具链链接。
find_program(DANMAKU_CARGO_EXECUTABLE cargo)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(danmaku_rust_triple aarch64-linux-android)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(danmaku_rust_triple armv7-linux-androideabi)
else()
    set(danmaku_rust_triple "")
endif()
if(DANMAKU_CARGO_EXECUTABLE AND danmaku_rust_triple)
    set(danmaku_wire_dir "${CMAKE_CURRENT_SOURCE_DIR}/../rust/danmaku-wire")
    # target 目录必须留在 CMake 二进制目录：绝不放回源码树（会污染 sourceContractInputs
    # 的 fileTree("src/main") 输入指纹，且有把预构建 .a 误当 Ninja 最新产物的风险）。
    set(danmaku_wire_target_dir "${CMAKE_CURRENT_BINARY_DIR}/danmaku-wire-target")
    set(danmaku_wire_static "${danmaku_wire_target_dir}/${danmaku_rust_triple}/release/libdanmaku_wire.a")
    add_custom_command(
        OUTPUT "${danmaku_wire_static}"
        COMMAND "${CMAKE_COMMAND}" -E env "CARGO_TARGET_DIR=${danmaku_wire_target_dir}"
            "${DANMAKU_CARGO_EXECUTABLE}" build --release --offline --locked
            --target "${danmaku_rust_triple}" --manifest-path "${danmaku_wire_dir}/Cargo.toml"
        # cargo 可执行文件本身也入依赖：工具链就地升级必须触发重建。
        DEPENDS "${DANMAKU_CARGO_EXECUTABLE}"
            "${danmaku_wire_dir}/Cargo.toml" "${danmaku_wire_dir}/Cargo.lock"
            "${danmaku_wire_dir}/rust-toolchain.toml" "${danmaku_wire_dir}/src/lib.rs"
        COMMENT "cargo build danmaku-wire (${ANDROID_ABI})"
        VERBATIM)
    # custom target 承载生成顺序，.a 经全路径 target_link_libraries 上链接行：
    # 把 .a 直接当 add_library 源文件的隐式行为在 CMake 4.x 不可靠（实测不上链接行）。
    add_custom_target(danmaku_wire_rust_archive DEPENDS "${danmaku_wire_static}")
    add_library(innocent_danmaku_wire SHARED danmaku_wire_jni.cpp)
    add_dependencies(innocent_danmaku_wire danmaku_wire_rust_archive)
    target_link_libraries(innocent_danmaku_wire PRIVATE "${danmaku_wire_static}")
    target_compile_options(innocent_danmaku_wire PRIVATE
        -Wall -Wextra -Werror -fvisibility=hidden
        -fno-exceptions -fno-rtti -ffunction-sections -fdata-sections)
    # -fno-exceptions/-fno-rtti applied on innocent_danmaku_wire target above.
    target_link_options(innocent_danmaku_wire PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,--exclude-libs,ALL"
        "-Wl,--gc-sections"
        "-Wl,--icf=safe")
elseif(CMAKE_BUILD_TYPE STREQUAL "Release")
    message(FATAL_ERROR "danmaku wire requires cargo (rustup with aarch64-linux-android and armv7-linux-androideabi targets) for release builds")
else()
    message(WARNING "danmaku wire skipped: cargo or supported ABI unavailable (debug tolerance; Kotlin falls back)")
endif()

# 纯 C++17 + ARM NEON 场景分类内核独立于 Rust danmaku-wire，不随 cargo 缺失而降级。
add_library(innocent_visual_sr_cls SHARED visual_sr_cls_jni.cpp)
target_compile_options(innocent_visual_sr_cls PRIVATE
    -Wall -Wextra -Werror -fvisibility=hidden
    -fno-exceptions -fno-rtti -ffunction-sections -fdata-sections
    $<$<NOT:$<CONFIG:Debug>>:-O3>)
target_link_options(innocent_visual_sr_cls PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,--exclude-libs,ALL"
    "-Wl,--gc-sections"
    "-Wl,--icf=safe")
