cmake_minimum_required(VERSION 3.24)

project(RansomGuardCudaEngine VERSION 1.0.0 LANGUAGES CXX)

include(CheckLanguage)
include(CTest)
find_package(Threads REQUIRED)

option(RG_ENABLE_CUDA "Build the NVIDIA CUDA backend when a CUDA compiler is available" ON)
option(RG_ENABLE_MPI "Build the optional OpenMPI JSON workers" OFF)
option(RG_BUILD_BENCHMARKS "Build the bounded native CPU/CUDA benchmark" ON)
option(RG_BUILD_JSON_WORKER "Build the JSON-line worker and its MPI variants" ON)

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

if(BUILD_TESTING)
    add_executable(rg_cuda_api_test tests/cuda_api_test.cpp)
    target_compile_features(rg_cuda_api_test PRIVATE cxx_std_17)
    target_link_libraries(rg_cuda_api_test PRIVATE rg_cuda)
    add_test(NAME rg_cuda_api_test COMMAND rg_cuda_api_test)
endif()

if(RG_BUILD_BENCHMARKS)
    add_executable(rg_native_benchmark tests/native_benchmark.cpp)
    target_compile_features(rg_native_benchmark PRIVATE cxx_std_17)
    target_link_libraries(rg_native_benchmark PRIVATE rg_cuda)
endif()

# Keep the C ABI library independent from JSON parsing. The process worker uses a
# pinned upstream release when no explicit include directory is supplied, so a
# clean checkout does not depend on a developer's WSL or package-manager paths.
set(RG_NLOHMANN_JSON_INCLUDE_DIR "" CACHE PATH
    "Optional existing include directory containing nlohmann/json.hpp")
if(RG_BUILD_JSON_WORKER OR RG_ENABLE_MPI)
    if(RG_NLOHMANN_JSON_INCLUDE_DIR)
        if(NOT EXISTS "${RG_NLOHMANN_JSON_INCLUDE_DIR}/nlohmann/json.hpp")
            message(FATAL_ERROR
                "RG_NLOHMANN_JSON_INCLUDE_DIR must contain nlohmann/json.hpp")
        endif()
        set(RG_JSON_INCLUDE_DIR "${RG_NLOHMANN_JSON_INCLUDE_DIR}")
    else()
        include(FetchContent)
        set(JSON_BuildTests OFF CACHE BOOL "Disable upstream dependency tests" FORCE)
        FetchContent_Declare(nlohmann_json
            URL https://github.com/nlohmann/json/releases/download/v3.12.0/json.tar.xz
            URL_HASH SHA256=42f6e95cad6ec532fd372391373363b62a14af6d771056dbfc86160e6dfff7aa
            DOWNLOAD_EXTRACT_TIMESTAMP TRUE
        )
        FetchContent_MakeAvailable(nlohmann_json)
        set(RG_JSON_INCLUDE_DIR "${nlohmann_json_SOURCE_DIR}/include")
    endif()
endif()

if(RG_BUILD_JSON_WORKER)
    add_executable(rg_json_worker src/rg_json_worker.cpp)
    target_compile_features(rg_json_worker PRIVATE cxx_std_17)
    target_include_directories(rg_json_worker PRIVATE "${RG_JSON_INCLUDE_DIR}")
    target_link_libraries(rg_json_worker PRIVATE rg_cuda)
    if(MSVC)
        target_compile_options(rg_json_worker PRIVATE /W4 /permissive-)
    else()
        target_compile_options(rg_json_worker PRIVATE -Wall -Wextra -Wpedantic)
    endif()
    install(TARGETS rg_json_worker RUNTIME DESTINATION bin)
else()
    message(STATUS "RG_BUILD_JSON_WORKER is OFF; JSON process workers will not be built")
endif()

if(RG_ENABLE_MPI)
    find_package(MPI REQUIRED COMPONENTS CXX)

    add_executable(rg_mpi_json_worker ../mpi/src/rg_mpi_json_worker.cpp)
    target_compile_features(rg_mpi_json_worker PRIVATE cxx_std_17)
    target_include_directories(rg_mpi_json_worker PRIVATE
        include
        "${RG_JSON_INCLUDE_DIR}"
    )
    target_link_libraries(rg_mpi_json_worker PRIVATE rg_cuda MPI::MPI_CXX)

    # Keep the previous synthetic MPI example available as a clearly labelled
    # comparison mode. It never consumes endpoint samples or claims detection.
    add_executable(rg_mpi_synthetic_worker ../mpi/src/mpi_json_interface.cpp)
    target_compile_features(rg_mpi_synthetic_worker PRIVATE cxx_std_17)
    target_include_directories(rg_mpi_synthetic_worker PRIVATE
        "${RG_JSON_INCLUDE_DIR}"
    )
    target_link_libraries(rg_mpi_synthetic_worker PRIVATE MPI::MPI_CXX)

    foreach(target rg_mpi_json_worker rg_mpi_synthetic_worker)
        if(MSVC)
            target_compile_options(${target} PRIVATE /W4 /permissive-)
        else()
            target_compile_options(${target} PRIVATE -Wall -Wextra -Wpedantic)
        endif()
    endforeach()

    install(TARGETS rg_mpi_json_worker rg_mpi_synthetic_worker RUNTIME DESTINATION bin)
endif()

install(TARGETS rg_cuda rg_cli
    RUNTIME DESTINATION bin
    LIBRARY DESTINATION lib
    ARCHIVE DESTINATION lib
)
install(FILES include/rg_cuda_api.h DESTINATION include)
