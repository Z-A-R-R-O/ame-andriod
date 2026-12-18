cmake_minimum_required(VERSION 3.22.1)
project(ame_omnivoice LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)

# Build ggml statically into libame_omnivoice_jni.so so Android only loads a single DSO.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_STATIC ON CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU ON CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_VULKAN ON CACHE BOOL "" FORCE)
set(GGML_VULKAN_USE_PYTHON_SHADER_GEN ON CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_BLAS OFF CACHE BOOL "" FORCE)
set(GGML_HIP OFF CACHE BOOL "" FORCE)
set(GGML_SYCL OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)

set(Vulkan_INCLUDE_DIR "${CMAKE_CURRENT_LIST_DIR}/third_party/Vulkan-Headers/include" CACHE PATH "" FORCE)
set(SPIRV-Headers_DIR "${CMAKE_CURRENT_LIST_DIR}/third_party/spirv-install/share/cmake/SPIRV-Headers" CACHE PATH "" FORCE)

if(ANDROID)
    # Match NDK sysroot libvulkan.so + shader tools automatically for both arm64-v8a and x86_64.
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(_AME_VULKAN_TRIPLE "aarch64-linux-android")
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(_AME_VULKAN_TRIPLE "x86_64-linux-android")
    elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(_AME_VULKAN_TRIPLE "arm-linux-androideabi")
    else()
        set(_AME_VULKAN_TRIPLE "${CMAKE_LIBRARY_ARCHITECTURE}")
    endif()
    set(_AME_VULKAN_LIB "${CMAKE_SYSROOT}/usr/lib/${_AME_VULKAN_TRIPLE}/${ANDROID_PLATFORM_LEVEL}/libvulkan.so")
    if(NOT EXISTS "${_AME_VULKAN_LIB}")
        set(_AME_VULKAN_LIB "${ANDROID_NDK}/toolchains/llvm/prebuilt/${ANDROID_HOST_TAG}/sysroot/usr/lib/${_AME_VULKAN_TRIPLE}/26/libvulkan.so")
    endif()
    set(Vulkan_LIBRARY "${_AME_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
    set(Vulkan_GLSLC_EXECUTABLE "${ANDROID_NDK}/shader-tools/${ANDROID_HOST_TAG}/glslc${CMAKE_EXECUTABLE_SUFFIX}" CACHE FILEPATH "" FORCE)
endif()

add_compile_definitions(GGML_MAX_NAME=128 OMNIVOICE_STATIC)
if(NOT MSVC)
    add_compile_definitions(_FORTIFY_SOURCE=2)
endif()
if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+i8mm+fp16" CACHE STRING "" FORCE)
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -march=armv8.2-a+dotprod+i8mm+fp16 -O3")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -march=armv8.2-a+dotprod+i8mm+fp16 -O3")
else()
    set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3")
    set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3")
endif()

# Embed static version string cleanly without requiring .git inside app/src/main/cpp/omnivoice
set(AME_OMNIVOICE_VERSION_H "${CMAKE_CURRENT_BINARY_DIR}/version.h")
file(WRITE "${AME_OMNIVOICE_VERSION_H}" "#pragma once\n#define OMNIVOICE_VERSION \"aether2-c860954\"\n")

set(GGML_SOURCE_DIR "${CMAKE_CURRENT_LIST_DIR}/omnivoice/ggml" CACHE PATH "" FORCE)
add_subdirectory("${GGML_SOURCE_DIR}" ggml)

add_library(omnivoice-core STATIC
    omnivoice/src/omnivoice.cpp
    omnivoice/src/pipeline-codec.cpp
    omnivoice/src/pipeline-tts.cpp
)
target_include_directories(omnivoice-core PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/omnivoice/src"
    "${CMAKE_CURRENT_LIST_DIR}/omnivoice/ggml/include"
    "${CMAKE_CURRENT_BINARY_DIR}"
)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(omnivoice-core PRIVATE -march=armv8.2-a+dotprod+i8mm+fp16 -O3 -DNDEBUG)
    target_compile_options(ggml-cpu PRIVATE -march=armv8.2-a+dotprod+i8mm+fp16 -O3 -DNDEBUG)
    target_compile_options(ggml-base PRIVATE -march=armv8.2-a+dotprod+i8mm+fp16 -O3 -DNDEBUG)
    target_compile_options(ggml-vulkan PRIVATE -O3 -DNDEBUG)
else()
    target_compile_options(omnivoice-core PRIVATE -O3 -DNDEBUG)
endif()
target_link_libraries(omnivoice-core PUBLIC ggml ggml-base ggml-cpu ggml-vulkan)

add_library(ame_omnivoice_jni SHARED
    ame_omnivoice_jni.cpp
)
target_link_libraries(ame_omnivoice_jni PRIVATE
    omnivoice-core
    android
    log
    atomic
    m
)
target_link_options(ame_omnivoice_jni PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)

add_library(ame_origin_train_jni SHARED
    ame_origin_train_jni.cpp
)
target_link_libraries(ame_origin_train_jni PRIVATE
    log
    atomic
    m
)
target_link_options(ame_origin_train_jni PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)

add_library(whisper-core STATIC
    whisper/whisper.cpp
    whisper/aneforge/whisper-aneforge.cpp
)
target_include_directories(whisper-core PUBLIC
    "${CMAKE_CURRENT_LIST_DIR}/whisper"
    "${CMAKE_CURRENT_LIST_DIR}/omnivoice/ggml/include"
)
target_compile_definitions(whisper-core PRIVATE
    WHISPER_VERSION="1.9.6"
)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    target_compile_options(whisper-core PRIVATE -march=armv8.2-a+dotprod+i8mm+fp16 -O3 -DNDEBUG)
else()
    target_compile_options(whisper-core PRIVATE -O3 -DNDEBUG)
endif()
target_link_libraries(whisper-core PUBLIC ggml ggml-base ggml-cpu ggml-vulkan)

add_library(ame_whisper_jni SHARED
    ame_whisper_jni.cpp
)
target_link_libraries(ame_whisper_jni PRIVATE
    whisper-core
    android
    log
    atomic
    m
)
target_link_options(ame_whisper_jni PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)

if(BUILD_OV_OPT_BENCH)
    set(OV_BENCH_SRC "" CACHE FILEPATH "Optional path to CLI benchmark source")
    if(OV_BENCH_SRC AND EXISTS "${OV_BENCH_SRC}")
        add_executable(ov_opt_bench "${OV_BENCH_SRC}")
        target_link_libraries(ov_opt_bench PRIVATE omnivoice-core atomic m)
        target_link_options(ov_opt_bench PRIVATE -Wl,--gc-sections)
    endif()
endif()
