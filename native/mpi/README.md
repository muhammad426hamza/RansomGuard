# RansomGuard MPI workers

This directory contains the repository-managed OpenMPI boundary. It builds beside the existing Person 2 native C ABI in `native/cuda`.

## Real endpoint-sample analysis

`rg_mpi_json_worker` accepts the Java version 1 `ANALYSIS_REQUEST` JSON-line contract. Rank 0 validates the bounded request (1 MiB input, 500 events, 16 KiB per sample, 8 MiB cumulative decoded sample bytes), decodes only `sampleBase64` values already supplied by the endpoint task, and partitions event descriptors and sample bytes with `MPI_Scatterv`. Each rank analyzes its disjoint samples by calling `rg_compute_entropy_batch_cpu` with one local CPU thread. Ranks reduce their event counters, gather compact feature rows, and report work counts. Rank 0 sorts the rows, aggregates the full event window, calls the existing `rg_score_activity_window` once, and emits one JSON result.

The result is `analysisMode=NATIVE`, `engine=ransomguard-mpi-c-api-v1`, `synthetic=false`, and `execution.backend=MPI_CPU`. It never opens event paths or reads local files. MPI ranks intentionally use the CPU C ABI: this machine exposes one GPU, and concurrent rank-level CUDA initialization would create contention rather than a verified hybrid design. The separate `PROCESS` JSON worker remains the direct CPU/CUDA auto-selection path.

The workers compute and aggregate features for every supplied sample, while the persisted `output.features` detail list is capped at 128 rows to stay below Java's 64 KiB result limit. `output.featureCount` reports the full sample count and `output.featureRowsTruncated` identifies omitted detail rows; these fields do not affect scoring.

Risk values are experimental indicators using Person 2's starter thresholds. They are not a verdict and do not create alerts. Endpoint samples are disabled by default; baseline entropy is not currently supplied by the endpoint agent, so entropy-delta indicators generally remain unavailable.

## Synthetic comparison worker

`rg_mpi_synthetic_worker` preserves the earlier standalone `mpi_json_interface.cpp` prototype as a separate comparison mode. It returns `SIMULATED`, `synthetic=true`, `detectionPerformed=false`. It generates its own synthetic data and does not analyze endpoint samples. The old standalone binaries and build directory were not copied.

## Build and run

Requirements: CMake 3.24+, a C++17 compiler, and OpenMPI development libraries. CMake fetches the pinned nlohmann/json source archive on first configure, validates its SHA-256, and stores it inside the ignored CMake build tree. The repository contains no downloaded third-party binaries. On Ubuntu/WSL, from the repository root:

```bash
cmake -S native/cuda -B native/cuda/build/mpi-cpu \
  -DCMAKE_BUILD_TYPE=Release -DRG_ENABLE_CUDA=OFF -DRG_ENABLE_MPI=ON
cmake --build native/cuda/build/mpi-cpu --parallel 4
mpirun --oversubscribe -np 4 native/cuda/build/mpi-cpu/rg_mpi_json_worker --json-stdin
```

The worker reads one JSON line from standard input and prints one JSON line on rank 0. `native/mpi/tests/run_mpi_tests.sh` builds the CPU/MPI targets and runs the safe rank-count, bounds, parity, synthetic-mode, and process-failure checks. The optional benchmark command is:

```bash
python3 native/mpi/tests/benchmark_mpi.py
```

The benchmark uses in-memory benign byte sequences, one warm-up, five measured trials, and identical requests for CPU serial, CPU parallel, and MPI with 1/2/4 ranks. Its process-level timings include MPI startup, validation, distribution, aggregation, and shutdown.

## Java launch configuration

Use `OPENMPI` for the native MPI worker. `RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON` is an optional JSON array inserted between launcher and `-np`; this allows Windows Java to call a WSL distribution without a shell wrapper. From the repository root, derive the WSL path for the current checkout:

```powershell
$env:RANSOMGUARD_ANALYSIS_MODE = 'OPENMPI'
$env:RANSOMGUARD_OPENMPI_LAUNCHER = 'wsl.exe'
$env:RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON = '["-d","Ubuntu-24.04","--","mpirun"]'
$repoRoot = (Resolve-Path '.').Path
$linuxRepoRoot = (wsl.exe -d Ubuntu-24.04 -- wslpath -a $repoRoot).Trim()
$env:RANSOMGUARD_OPENMPI_EXECUTABLE = "$linuxRepoRoot/native/cuda/build/mpi-cpu/rg_mpi_json_worker"
$env:RANSOMGUARD_OPENMPI_RANKS = '4'
```

Configure the process timeout with `RANSOMGUARD_ANALYSIS_TIMEOUT` (ISO-8601, default `PT30S`). Set environment variables before starting the Java worker. Each machine must build the executable in its own checkout; do not copy a WSL binary between machines.

## MPI/CUDA boundary

The OpenMPI target documented above links `rg_cuda` to reuse the native implementation and scorer, but deliberately calls the CPU reference API. On Windows, the same real MPI worker also supports Microsoft MPI and a controlled CUDA hybrid: use --gpu-ranks N to require CUDA on the first N ranks, and leave the remaining ranks on CPU. A failed CUDA initialization returns an error instead of silently switching that rank to CPU. With the single RTX A2000, the supported Java default is one GPU rank. The verified Windows build and the MSMPI_CUDA Java configuration are documented in docs/CUDA_INTEGRATION.md.

## Windows Microsoft MPI and CUDA

Configure the Windows-host toolchain and verify the native CUDA/API and hybrid rank parity with:

~~~powershell
.\scripts\validate-environment.ps1 -RequireWindowsCuda -RequireWindowsMpi
.\scripts\build-project.ps1 -NativeBuild WindowsHybrid -BuildDirectoryName windows-hybrid-local
~~~

The CMake build fetches the pinned JSON parser dependency unless `-JsonIncludeDirectory` is supplied for offline use. It does not install system dependencies or alter persistent PATH. The test suite compares CPU and CUDA features and verifies two MS-MPI ranks with one required CUDA rank. The build script's CUDA smoke test and hybrid suite require an actual visible GPU. WSL OpenMPI remains CPU-only; CUDA Toolkit installation in WSL is not needed for this configuration.
