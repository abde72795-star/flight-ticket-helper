cmake_minimum_required(VERSION 3.22.1)
project(kodomo_ppocr_ncnn LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(THIRD_PARTY_DIR "${CMAKE_CURRENT_LIST_DIR}/third_party")

# Select OpenCV for the ABI being compiled. Taking the first config can silently
# select abi-x86 while Gradle is building arm64-v8a.
file(GLOB_RECURSE OPENCV_CONFIGS
    "${THIRD_PARTY_DIR}/*OpenCVConfig.cmake"
)
if(NOT OPENCV_CONFIGS)
    message(FATAL_ERROR "OpenCVConfig.cmake was not found under ${THIRD_PARTY_DIR}/opencv-mobile")
endif()
set(OPENCV_CONFIG_FOR_ABI "")
foreach(CONFIG_FILE IN LISTS OPENCV_CONFIGS)
    if(CONFIG_FILE MATCHES "/abi-${ANDROID_ABI}/OpenCVConfig.cmake$")
        set(OPENCV_CONFIG_FOR_ABI "${CONFIG_FILE}")
        break()
    endif()
endforeach()
if(NOT OPENCV_CONFIG_FOR_ABI)
    message(FATAL_ERROR "OpenCV prebuilt package has no ${ANDROID_ABI} OpenCVConfig.cmake")
endif()
get_filename_component(OpenCV_DIR "${OPENCV_CONFIG_FOR_ABI}" DIRECTORY)

file(GLOB_RECURSE NCNN_CONFIGS
    "${THIRD_PARTY_DIR}/*ncnnConfig.cmake"
)
if(NOT NCNN_CONFIGS)
    message(FATAL_ERROR "ncnnConfig.cmake was not found under ${THIRD_PARTY_DIR}/ncnn")
endif()
set(NCNN_CONFIG_FOR_ABI "")
foreach(CONFIG_FILE IN LISTS NCNN_CONFIGS)
    if(CONFIG_FILE MATCHES "/${ANDROID_ABI}/lib/cmake/ncnn/ncnnConfig.cmake$")
        set(NCNN_CONFIG_FOR_ABI "${CONFIG_FILE}")
        break()
    endif()
endforeach()
if(NOT NCNN_CONFIG_FOR_ABI)
    message(FATAL_ERROR "NCNN prebuilt package has no ${ANDROID_ABI} CMake config")
endif()
get_filename_component(ncnn_DIR "${NCNN_CONFIG_FOR_ABI}" DIRECTORY)

find_package(OpenCV REQUIRED core imgproc)
find_package(ncnn REQUIRED)
add_library(kodomo_ppocr_ncnn SHARED ppocrv5ncnn.cpp ppocrv5.cpp)
target_include_directories(kodomo_ppocr_ncnn PRIVATE ${OpenCV_INCLUDE_DIRS})
target_compile_options(kodomo_ppocr_ncnn PRIVATE -O3 -fvisibility=hidden)
# KMK -->
# Compiles the opt-in Vulkan path. It fails the build against an NCNN package without Vulkan.
option(SHINPO_ENABLE_NCNN_VULKAN "Compile the opt-in Vulkan path of the NCNN engine" ON)
if(SHINPO_ENABLE_NCNN_VULKAN)
    target_compile_definitions(kodomo_ppocr_ncnn PRIVATE SHINPO_ENABLE_NCNN_VULKAN=1)
endif()
# KMK <--
target_link_libraries(kodomo_ppocr_ncnn ncnn ${OpenCV_LIBS} android log jnigraphics dl)
