cmake_minimum_required(VERSION 3.22.1)
project(termux-ghostty LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Legacy Termux PTY / subprocess JNI library (unchanged)
add_library(termux SHARED
    ../jni/termux.c
)
target_link_options(termux PRIVATE
    -Wl,-z,max-page-size=16384
)

# Prebuilt libghostty-vt static library per ABI
set(GHOSTTY_VT_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/ghostty-vt/${ANDROID_ABI}")
if(NOT EXISTS "${GHOSTTY_VT_DIR}/lib/libghostty-vt.a")
    message(FATAL_ERROR "Missing libghostty-vt.a for ABI ${ANDROID_ABI} at ${GHOSTTY_VT_DIR}/lib/libghostty-vt.a")
endif()

add_library(ghostty-vt STATIC IMPORTED)
set_target_properties(ghostty-vt PROPERTIES
    IMPORTED_LOCATION "${GHOSTTY_VT_DIR}/lib/libghostty-vt.a"
    INTERFACE_INCLUDE_DIRECTORIES "${GHOSTTY_VT_DIR}/include"
)

# Ghostty VT JNI bridge shared library
add_library(termux-ghostty SHARED
    ghostty_jni.cpp
)

target_include_directories(termux-ghostty PRIVATE
    "${GHOSTTY_VT_DIR}/include"
)

find_library(LOG_LIB log)
find_library(ANDROID_LIB android)

target_link_libraries(termux-ghostty PRIVATE
    ghostty-vt
    ${LOG_LIB}
    ${ANDROID_LIB}
)

target_link_options(termux-ghostty PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
)
