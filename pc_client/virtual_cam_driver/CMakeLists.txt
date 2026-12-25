cmake_minimum_required(VERSION 3.20)
project(PrismCamDriver LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Static MSVC runtime so end-user PCs need zero extra VC++ Redistributable installs
if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>")
endif()

if(CMAKE_SIZEOF_VOID_P EQUAL 8)
    set(DRIVER_OUTPUT_NAME "PrismCamDriver_x64")
else()
    set(DRIVER_OUTPUT_NAME "PrismCamDriver_x86")
endif()

add_library(${DRIVER_OUTPUT_NAME} SHARED
    src/dllmain.cpp
    src/prismcam_filter.cpp
    src/prismcam_pin.cpp
    src/prismcam_enums.cpp
    src/shm_reader.cpp
    PrismCamDriver.def
)

target_include_directories(${DRIVER_OUTPUT_NAME} PRIVATE src)

target_compile_definitions(${DRIVER_OUTPUT_NAME} PRIVATE
    WIN32_LEAN_AND_MEAN
    NOMINMAX
    UNICODE
    _UNICODE
    _CRT_SECURE_NO_WARNINGS
)

if(MSVC)
    target_compile_options(${DRIVER_OUTPUT_NAME} PRIVATE
        /W3
        /EHsc
        /MP
    )
endif()

target_link_libraries(${DRIVER_OUTPUT_NAME} PRIVATE
    strmiids
    uuid
    ole32
    oleaut32
    advapi32
    user32
    winmm
)

set_target_properties(${DRIVER_OUTPUT_NAME} PROPERTIES
    OUTPUT_NAME "${DRIVER_OUTPUT_NAME}"
    PREFIX ""
)
