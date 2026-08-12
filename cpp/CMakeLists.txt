cmake_minimum_required(VERSION 3.20)
project(mini-qmd-cpp
    VERSION 0.1.0
    LANGUAGES CXX C
    DESCRIPTION "mini-qmd: RAG search engine - C++ layer")

# ─── C++20 全局设置 ─────────────────────────────────
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)

# ─── 第三方依赖 ─────────────────────────────────────
include(FetchContent)

# nlohmann/json（header-only JSON 库）
FetchContent_Declare(
    nlohmann_json
    GIT_REPOSITORY https://github.com/nlohmann/json.git
    GIT_TAG v3.11.3
    GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(nlohmann_json)

# 编译选项（仅应用到本项目，不污染 llama.cpp）
# 具体设置在各子目录 CMakeLists.txt 中

# ─── llama.cpp 作为 subdirectory ────────────────────
# 期望路径：cpp/third_party/llama.cpp
# 创建方式：git submodule add https://github.com/ggml-org/llama.cpp third_party/llama.cpp
# 或直接 symlink: ln -s /home/magene/runtime/ai/llama.cpp third_party/llama.cpp

set(LLAMA_THIRD_PARTY "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
if(EXISTS "${LLAMA_THIRD_PARTY}/CMakeLists.txt")
    message(STATUS "Found llama.cpp at ${LLAMA_THIRD_PARTY}")
    # llama.cpp 构建选项
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    add_subdirectory(third_party/llama.cpp)
else()
    message(FATAL_ERROR
        "llama.cpp not found at ${LLAMA_THIRD_PARTY}\n"
        "Run: cd cpp && ln -s /home/magene/runtime/ai/llama.cpp third_party/llama.cpp")
endif()

# ─── 子项目 ──────────────────────────────────────────
add_subdirectory(engine)
add_subdirectory(cli)
add_subdirectory(server)
