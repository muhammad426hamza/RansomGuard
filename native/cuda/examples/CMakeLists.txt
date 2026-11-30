cmake_minimum_required(VERSION 3.24)

project(RansomGuardNativeExample LANGUAGES CXX)

# Build the existing native library as a subproject without editing its CMake file.
add_subdirectory(
    "${CMAKE_CURRENT_LIST_DIR}/.."
    "${CMAKE_CURRENT_BINARY_DIR}/ransomguard-engine")

add_executable(rg_api_example rg_api_example.cpp)
target_compile_features(rg_api_example PRIVATE cxx_std_17)
target_link_libraries(rg_api_example PRIVATE rg_cuda)
