find_package(fmt REQUIRED)

add_executable(qmd-cli src/main.cpp)
target_link_libraries(qmd-cli PRIVATE qmd::engine fmt::fmt)
target_compile_features(qmd-cli PRIVATE cxx_std_20)
target_compile_options(qmd-cli PRIVATE
    -Wall -Wextra
    $<$<CONFIG:Release>:-O3>
    $<$<CONFIG:Debug>:-O0 -g>
)
