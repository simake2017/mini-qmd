add_executable(qmd-engine-server src/main.cpp)
target_link_libraries(qmd-engine-server PRIVATE qmd::engine nlohmann_json::nlohmann_json)
target_compile_features(qmd-engine-server PRIVATE cxx_std_20)
target_compile_options(qmd-engine-server PRIVATE
    -Wall -Wextra
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:Debug>:-O0 -g>
)
