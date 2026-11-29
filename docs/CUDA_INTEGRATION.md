# CUDA Integration Handover

## Native engine

Person 2's native module is in native/cuda. It includes a C-compatible header, CPU reference implementation, optional CUDA batch kernel, configurable behavioral risk scoring, CMake build configuration, and a synthetic-data command-line demo. The exact calling and memory contract is in docs/NATIVE_ENGINE_HANDOFF.md.

The public batch API receives caller-owned bounded byte samples and writes caller-owned feature records. The automatic entry point selects CUDA when a runtime and device are available; it otherwise falls back to CPU. The CPU entry point supports serial or multithreaded execution. The risk scorer takes window metrics and returns a normalized score, severity, reason flags, and per-indicator points.

The Java master has an AnalysisTaskService, a DetectionEngine seam, a labelled synthetic engine, and bounded external-process adapters. These define a route for later integration without changing TCP event formats or durable task storage. The native engine is not yet integrated into the Java or MPI paths.

## Build and runtime limits

The current development environment exposes a C++ compiler and an NVIDIA Quadro RTX 5000 (driver 572.76; nvidia-smi reports CUDA 12.8), but does not expose nvcc or CMake. The driver-reported CUDA version is not the Toolkit compiler. CUDA source is therefore present but has not been compiled or run in this environment. The CPU shared library and CLI compiled directly with MinGW g++; CMake is unavailable here, so the documented CMake configuration has not been exercised. A CPU-only native build can also be produced with CMake on a machine where CMake is installed. The inspected machine did not expose a CUDA toolkit, MPI compiler, or MPI launcher, so no GPU or MPI performance claims can be made from the source alone.

A CUDA-capable target needs an NVIDIA driver, a CUDA Toolkit, CMake 3.24 or newer, and a host compiler supported by the installed Toolkit. The Windows CUDA host compiler must be the matching Visual Studio C++ toolchain. A driver installation by itself is not enough to compile CUDA source.

## Integration plan

1. Person 3 should review native/cuda/include/rg_cuda_api.h and confirm the exact struct layouts and function signatures with the MPI worker.
2. Use the caller-owned RgFileSample buffers and RgFileFeatures outputs; no native allocation crosses the ABI.
3. Define whether the MPI protocol transmits detailed 256-bin histograms or only aggregated RgActivityMetrics. Prefer compact metrics unless histograms are needed for the assignment.
4. Keep Java event parsing, task persistence, and result collection independent from the CUDA library. Use an agreed bounded boundary if the Java service invokes the MPI/native worker.
5. Compare CPU and CUDA output on the same harmless synthetic inputs before recording performance.
6. Measure both kernel time and complete pipeline time, including transfers, startup, and aggregation.

## Validation before claiming native integration

Build the CPU library and CLI first. On a CUDA target, build the CUDA backend, run the synthetic CLI, compare feature histograms and entropy with the CPU reference, then record the GPU model, driver, Toolkit, compiler, sample sizes, repeated timings, and output validation. Do not mark CUDA operational until those checks pass.

The included CLI uses in-memory synthetic bytes only. It never reads or changes endpoint files.
