cmake_minimum_required(VERSION 3.22.1)
project(voima_panel_daemon LANGUAGES CXX)

add_executable(voima_panel_daemon
    voima_panel_daemon.cpp
)

set_target_properties(voima_panel_daemon PROPERTIES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}"
    PREFIX ""
    SUFFIX ""
    OUTPUT_NAME "libvoima_panel_daemon.so"
)

target_compile_options(voima_panel_daemon PRIVATE
    -O2
    -fPIE
    -Wall
    -Wextra
    -fno-exceptions
    -fno-rtti
)

target_link_options(voima_panel_daemon PRIVATE
    -pie
)

find_library(LOG_LIB log REQUIRED)
target_link_libraries(voima_panel_daemon PRIVATE ${LOG_LIB})

add_library(voima_input SHARED voima_input.cpp voima_screen.cpp voima_axis.cpp)
target_link_libraries(voima_input PRIVATE android nativewindow)

set_target_properties(voima_input PROPERTIES
    CXX_STANDARD 17
    CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF
    CXX_VISIBILITY_PRESET hidden
)

target_compile_options(voima_input PRIVATE
    -O2
    -Wall
    -Wextra
    -fno-exceptions
    -fno-rtti
)
