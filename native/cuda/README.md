# RansomGuard native analysis engine

This directory contains Person 2's native C++17 analysis module. It accepts bounded byte samples from its caller, computes byte histograms and Shannon entropy on CPU or CUDA, and scores already aggregated file activity. It does not monitor endpoints, read directory trees, change files, encrypt files, or implement MPI.

## Build

CMake 3.24 or newer is required. CUDA is optional at configure time; when CMake finds a CUDA compiler and toolkit 11.0 or newer, it builds the CUDA backend into the same shared library. Without a CUDA compiler, CMake builds the CPU library and the command-line demo.

On Linux:

    cmake -S native/cuda -B native/cuda/build -DCMAKE_BUILD_TYPE=Release -DRG_ENABLE_CUDA=ON
    cmake --build native/cuda/build --config Release

On Windows, use a Visual Studio C++ toolchain for CUDA builds. A CPU-only MinGW build is also possible if CMake and MinGW Makefiles are installed:

    cmake -S native/cuda -B native/cuda/build -G "MinGW Makefiles" -DRG_ENABLE_CUDA=OFF
    cmake --build native/cuda/build

The shared library is named librg_cuda.so on Linux and rg_cuda.dll on Windows. The standalone executable is rg_cli (rg_cli.exe on Windows). CMake writes products under the selected build directory.

For CUDA builds, install the NVIDIA driver, a CUDA Toolkit supported by the installed CMake version, and a host compiler supported by that Toolkit. On Windows, CUDA compilation requires the matching Visual Studio C++ toolchain; MinGW is not a supported CUDA host compiler. Set CMAKE_CUDA_ARCHITECTURES to the compute capability of the deployment GPU when the CMake default is unsuitable. A driver alone is insufficient to compile the CUDA source.

## Run the harmless demo

Run rg_cli with no arguments for a small in-memory workload. Optional arguments are sample count, bytes per sample, and CPU worker count. For example:

    native/cuda/build/rg_cli 256 65536 8

The demo creates constant, patterned, and pseudorandom buffers in memory. It compares serial CPU, multithreaded CPU, and the automatic backend; checks that the resulting histograms and entropy values agree; and prints measured timings for that run. The automatic path uses CUDA only when a CUDA device is available. Otherwise, it uses the CPU implementation and labels GPU timing unavailable. No benchmark numbers are included in this repository because they must be measured on the target machine.

## Native interface

The public header is include/rg_cuda_api.h. It is a C-compatible, version 1.0 API. Callers allocate all input and output memory. The library does not retain pointers after a call and does not return heap allocations that the caller must free.

For each RgFileSample, data points to byte_size readable bytes. An empty sample may use a null data pointer. baseline_entropy must be between 0 and 8, or RG_NO_BASELINE_ENTROPY if no baseline exists. The output histogram contains 256 uint64_t counters, one for each byte value. Entropy is measured in bits per byte and ranges from 0 to 8. entropy_delta is current entropy minus the baseline, or zero when no baseline is supplied; the baseline-present flag distinguishes that zero from a real zero change.

rg_compute_entropy_batch selects CUDA when available and otherwise uses the CPU reference. RG_COMPUTE_REQUIRE_CUDA makes lack of a device an error. RG_COMPUTE_FORCE_CPU skips CUDA. The explicit CPU API takes worker_count: one selects serial processing; zero selects the detected hardware concurrency. All functions return an RgStatus and leave ownership of buffers with the caller. See docs/NATIVE_ENGINE_HANDOFF.md for exact data layouts, error meanings, and Person 3 integration steps.

## Performance fields

RgExecutionInfo.elapsed_ms measures the whole API call, including packing, memory transfers, and CUDA setup. kernel_ms is measured with CUDA events and includes kernel launches only. For CPU calls, worker_count is the number of worker threads used. For CUDA, processing_units reports multiprocessor count times maximum resident hardware threads per multiprocessor as reported by the runtime. These are comparison aids, not interchangeable processor counts. Record the GPU and CPU models, compiler, toolkit, sample sizes, batch count, warm-up policy, repeated trials, and whether the measurement includes transfers when publishing results.

Speedup = serial CPU elapsed time / parallel elapsed time.

CPU efficiency = speedup / CPU worker count.

CUDA pipeline efficiency in the demo uses speedup / reported GPU hardware threads. Explain that denominator with the hardware details; do not compare it directly to CPU worker efficiency. MPI and hybrid MPI plus CUDA timings must be collected after Person 3 integrates the engine.

## Detection model

The default risk configuration is an initial classroom calibration, not a production security policy. It assigns relative weights of 25, 20, 10, 25, and 20 to modification count, combined creation/deletion count, inferred renames, positive mean entropy delta, and high-entropy changes. Each value saturates at its configured threshold, and the weighted contributions are normalized to 100 points. Default saturation thresholds are 100 modifications, 40 creates plus deletes, 20 inferred renames, 5 high-entropy changes, and a positive mean entropy delta of 1.5 bits per byte. Severity boundaries are 25, 50, and 80. A canary modification raises the score to at least 100 by default.

These numbers are placeholders for demonstration. Tune them using labeled benign and harmless synthetic activity from the expected environment, document false positive and false negative rates, and revise before using the model outside the lab. Entropy alone does not trigger a ransomware conclusion. RgRiskResult carries a bit for each contributing reason and point values for each scoring component.

## Current build status

The CPU shared library and CLI were compiled with MinGW g++ in the current environment. The CLI was not run. The CUDA backend has not been compiled or run because nvcc is unavailable; CMake is also unavailable here. Do not claim GPU correctness, speedup, or CUDA support on a target until it has been built and compared with the CPU reference on that target.
