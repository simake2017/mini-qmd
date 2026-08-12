# qmd-engine 核心库
find_package(fmt REQUIRED)

add_library(qmd-engine STATIC
    src/engine.cpp
)

target_include_directories(qmd-engine
    PUBLIC
        $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/include>
        $<INSTALL_INTERFACE:include>
)

target_link_libraries(qmd-engine
    PUBLIC
        llama        # llama.cpp 主库
        ggml         # ggml 基础库
    PRIVATE
        fmt::fmt     # 格式化库（替代 C++20 <format>）
)

target_compile_features(qmd-engine PUBLIC cxx_std_20)

target_compile_options(qmd-engine PRIVATE
    -Wall -Wextra -Wpedantic
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:Debug>:-O0 -g>
)

# 别名目标（给上层使用更清晰）
add_library(qmd::engine ALIAS qmd-engine)
