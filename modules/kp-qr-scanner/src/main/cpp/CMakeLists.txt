cmake_minimum_required(VERSION 3.22.1)
project(qrscanner CXX C)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(THIRD_PARTY ${CMAKE_CURRENT_SOURCE_DIR}/../../../third_party)
set(NCNN_DIR ${THIRD_PARTY}/ncnn-20261020)
set(ZXING_DIR ${THIRD_PARTY}/zxing-cpp-3.2.2)
if(NOT EXISTS ${NCNN_DIR} OR NOT EXISTS ${ZXING_DIR})
    message(FATAL_ERROR "Native sources are missing. Run scripts/fetch-deps.sh")
endif()

# Only QR codes. The old writer has no dependencies and is enough to show one.
set(BUILD_SHARED_LIBS OFF)
set(ZXING_READERS ON)
set(ZXING_WRITERS OLD)
set(ZXING_C_API OFF)
foreach(format 1D AZTEC DATAMATRIX MAXICODE PDF417)
    set(ZXING_ENABLE_${format} OFF CACHE BOOL "" FORCE)
endforeach()
add_subdirectory(${ZXING_DIR}/core zxing EXCLUDE_FROM_ALL)

include(ncnn.cmake)

add_library(engine STATIC qr_code.cpp wechat_detector.cpp)
target_include_directories(engine PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_link_libraries(engine PUBLIC ZXing::ZXing ncnn)
target_compile_options(engine PRIVATE -Wall -Wextra)

if(ANDROID)
    add_library(qrscanner SHARED jni.cpp)
    target_compile_options(qrscanner PRIVATE -Wall -Wextra)
    # Without --exclude-libs the static libraries export their symbols and nothing can be dropped.
    target_link_options(qrscanner PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
    target_link_libraries(qrscanner PRIVATE engine android log)
else()
    # The same engine on the computer, to compare detectors over a folder of pictures.
    add_executable(qrbench host/qrbench.cpp)
    target_link_libraries(qrbench PRIVATE engine)
endif()
