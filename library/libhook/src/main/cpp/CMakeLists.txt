cmake_minimum_required(VERSION 3.22.1)
project(hyperdusk_home_probe LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

add_library(hyperdusk_home_probe SHARED
    home_probe.cpp
)

target_compile_options(hyperdusk_home_probe PRIVATE
    -Wall
    -Wextra
    -fvisibility=hidden
)

find_library(log-lib log)

target_link_libraries(hyperdusk_home_probe
    ${log-lib}
    dl
)
