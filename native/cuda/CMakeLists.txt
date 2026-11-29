cmake_minimum_required(VERSION 3.24)

project(RansomGuardCudaEngine VERSION 1.0.0 LANGUAGES CXX)

include(CheckLanguage)
find_package(Threads REQUIRED)

option(RG_ENABLE_CUDA "Build the NVIDIA CUDA backend when a CUDA compiler is available" ON)

add_library(rg_cuda SHARED
    src/cpu_analyzer.cpp
    src/detector.cpp
)
target_include_directories(rg_cuda
    PUBLIC include
    PRIVATE src
)
target_compile_features(rg_cuda PUBLIC cxx_std_17)
target_compile_definitions(rg_cuda PRIVATE RG_CUDA_BUILD=1)
target_link_libraries(rg_cuda PRIVATE Threads::Threads)
set_target_properties(rg_cuda PROPERTIES
    OUTPUT_NAME rg_cuda
    VERSION 1.0.0
    SOVERSION 1
    CXX_VISIBILITY_PRESET hidden
    VISIBILITY_INLINES_HIDDEN YES
)

if(RG_ENABLE_CUDA)
    check_language(CUDA)
    if(CMAKE_CUDA_COMPILER)
        enable_language(CUDA)
        find_package(CUDAToolkit 11.0 REQUIRED)
        target_sources(rg_cuda PRIVATE src/entropy.cu)
        target_compile_definitions(rg_cuda PRIVATE RG_WITH_CUDA=1)
        target_link_libraries(rg_cuda PRIVATE CUDA::cudart)
        set_target_properties(rg_cuda PROPERTIES
            CUDA_STANDARD 17
            CUDA_STANDARD_REQUIRED YES
            CUDA_SEPARABLE_COMPILATION ON
        )
        message(STATUS "RansomGuard CUDA backend enabled")
    else()
        target_compile_definitions(rg_cuda PRIVATE RG_WITH_CUDA=0)
        message(STATUS "CUDA compiler not found; building CPU-only native library")
    endif()
else()
    target_compile_definitions(rg_cuda PRIVATE RG_WITH_CUDA=0)
    message(STATUS "RG_ENABLE_CUDA is OFF; building CPU-only native library")
endif()

if(MSVC)
    target_compile_options(rg_cuda PRIVATE
        $<$<COMPILE_LANGUAGE:CXX>:/W4>
        $<$<COMPILE_LANGUAGE:CXX>:/permissive->
    )
else()
    target_compile_options(rg_cuda PRIVATE
        $<$<COMPILE_LANGUAGE:CXX>:-Wall>
        $<$<COMPILE_LANGUAGE:CXX>:-Wextra>
        $<$<COMPILE_LANGUAGE:CXX>:-Wpedantic>
    )
endif()

add_executable(rg_cli src/rg_cli.cpp)
target_compile_features(rg_cli PRIVATE cxx_std_17)
target_link_libraries(rg_cli PRIVATE rg_cuda)

install(TARGETS rg_cuda rg_cli
    RUNTIME DESTINATION bin
    LIBRARY DESTINATION lib
    ARCHIVE DESTINATION lib
)
install(FILES include/rg_cuda_api.h DESTINATION include)
