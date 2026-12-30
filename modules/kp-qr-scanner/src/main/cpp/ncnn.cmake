# ncnn from source with only the layers of the detector: the prebuilt library registers every
# layer it knows, so the linker cannot drop them and they would add several MB.
set(NCNN_SHARED_LIB OFF CACHE BOOL "" FORCE)
foreach(off VULKAN OPENMP INT8 WEIGHT_QUANT BF16 BATCH C_API BUILD_TOOLS BUILD_EXAMPLES BUILD_BENCHMARK BUILD_TESTS INSTALL_SDK
        PIXEL_ROTATE PIXEL_AFFINE PIXEL_DRAWING VALIDATION
        ARM82DOT ARM82FP16FML ARM84BF16 ARM84I8MM ARM86SVE
        AVX AVX2 FMA F16C XOP AVX512)
    set(NCNN_${off} OFF CACHE BOOL "" FORCE)
endforeach()
# On Android ncnn turns them off for whoever links it, and zxing-cpp needs them.
set(NCNN_DISABLE_EXCEPTION OFF CACHE BOOL "" FORCE)
set(NCNN_DISABLE_RTTI OFF CACHE BOOL "" FORCE)
# Half precision, chosen at run time: twice as fast on any phone of the last years.
set(NCNN_ARM82 ON CACHE BOOL "" FORCE)
set(NCNN_RUNTIME_CPU ON CACHE BOOL "" FORCE)

# What detect.param uses, and what ncnn creates by itself for it.
set(used batchnorm concat convolution convolutiondepthwise detectionoutput eltwise flatten input permute
    pooling priorbox relu reshape scale softmax split
    packing cast padding innerproduct)
file(STRINGS ${NCNN_DIR}/src/CMakeLists.txt lines REGEX "^ncnn_add_layer\\(")
foreach(line ${lines})
    string(REGEX REPLACE "^ncnn_add_layer\\(([A-Za-z0-9_]+).*" "\\1" name "${line}")
    string(TOLOWER ${name} name)
    if(NOT name IN_LIST used)
        set(WITH_LAYER_${name} OFF CACHE BOOL "" FORCE)
    endif()
endforeach()
add_subdirectory(${NCNN_DIR} ncnn EXCLUDE_FROM_ALL)
