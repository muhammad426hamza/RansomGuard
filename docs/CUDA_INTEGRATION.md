# CUDA and Windows MS-MPI Integration

## Verified host environment

CUDA Toolkit and the native hybrid build are installed on the Windows host only. WSL remains the existing CPU-only OpenMPI environment; no CUDA Toolkit or Linux GPU driver was installed there.

| Component | Verified version or device |
|---|---|
| Windows | Windows 11 |
| GPU | NVIDIA RTX A2000 Laptop GPU, 4 GB, compute capability 8.6 |
| Driver | 610.60 |
| CUDA Toolkit | 13.5.37, discovered on the Windows verification host through its Toolkit installation settings |
| Host compiler | Visual Studio 2026, MSVC 19.52 |
| CMake | 4.3.1 |
| Microsoft MPI | 10.1.12498.18 |

The CUDA compiler is nvcc.exe in the Toolkit bin directory. Toolkit installation did not replace the Windows NVIDIA driver. The installer registered CUDA_PATH; build scripts set CUDA variables and PATH only for the build process. Microsoft documents the supported CUDA/Visual Studio combinations in the [Windows CUDA installation guide](https://docs.nvidia.com/cuda/cuda-installation-guide-microsoft-windows/).

## Native implementation and Java boundary

The native module in native/cuda provides a CPU reference, a CUDA batch entropy kernel, feature extraction, behavioral risk scoring, and a versioned caller-owned C ABI. CUDA is an optional CMake language/backend. The JSON worker accepts only bounded sample bytes provided in task input and never opens event paths.

The Java backend offers:

- PROCESS: invokes the bounded JSON worker and uses its configured automatic CPU/CUDA selection.
- OPENMPI: uses the repository-managed OpenMPI CPU worker, typically in WSL.
- MSMPI: uses Microsoft MPI CPU ranks on Windows.
- MSMPI_CUDA: uses Microsoft MPI and requires CUDA on the selected GPU ranks. One GPU rank is the default; other ranks use the CPU path. A requested GPU rank fails if it cannot confirm CUDA rather than silently falling back.

The MPI worker partitions event samples, computes rank-local features, aggregates results on rank 0, and invokes the shared scorer once. Its result reports MPI_CUDA only when a CUDA rank actually executed. The existing TCP event formats and SQLite/REST contracts are unchanged.

## Build and verify on Windows

The repository scripts discover tools from the active terminal and standard installation locations. They do not install software or change persistent system PATH:

~~~powershell
.\scripts\validate-environment.ps1 -RequireWindowsCuda -RequireWindowsMpi
.\scripts\build-project.ps1 -NativeBuild WindowsHybrid -BuildDirectoryName windows-hybrid-local
~~~

The initial CMake configure fetches the pinned nlohmann/json 3.12.0 source archive from its official release and verifies its SHA-256; an existing include directory can be supplied with `-JsonIncludeDirectory` for offline builds. The script discovers the installed Visual Studio generator, CUDA Toolkit and visible GPU architecture, and Microsoft MPI launcher. WindowsHybrid builds Release targets, runs CTest and the native MPI/CUDA parity suite, then requires a CUDA worker smoke test. WindowsCUDA builds the standalone CUDA backend. MPI builds and tests under WSL are selected separately with `-NativeBuild MPI` and remain CPU-only.

For a CPU-only demonstration, use `-NativeBuild CPU`; it does not require a GPU or MPI installation. The scripts print clear errors when a required tool is missing and accept explicit tool paths through their parameters when discovery is unavailable.

## Verified execution

On this host, the CUDA + MS-MPI Release configuration compiled successfully. CTest passed the native API test with a visible CUDA device. The test compares CPU and GPU feature rows and histograms for empty, low-entropy, high-entropy, unequal-size, and repeated safe samples. It also checks required-CUDA failure behavior when no device is available.

The Windows JSON worker was run with --require-cuda and returned execution.backend=CUDA. The native MS-MPI test used two ranks and one required CUDA rank; it returned execution.backend=MPI_CUDA, reported one active GPU rank, and matched the CPU reference for features, activity, and risk. The WindowsHybrid build script separately ran the Java-to-MS-MPI/CUDA adapter test with explicit integration settings. A standalone backend `mvn verify` without native integration settings skips both optional native-adapter tests. WSL OpenMPI CPU regression remains a separate 8-pass/1-skip suite; its CUDA-only test is skipped because WSL has no Toolkit.

For the 64 MiB native API workload, required CUDA was faster than single-thread CPU (31.826 ms versus 37.468 ms) but slower than adaptive CPU (5.765 ms) and four CPU workers (11.000 ms). At process level, the tested MPI_CUDA configurations were slower than CPU serial because process and MPI setup dominate. Kernel time is separated from API time. See native-analysis-benchmarks.md and the timestamped raw CSV/JSON files in benchmark-results.

## Performance and limits

- The RTX A2000 has one GPU and 4 GB of VRAM. Keep MSMPI_CUDA GPU ranks bounded; one is the default.
- Small batches pay CUDA launch, transfer, context, and process costs. CUDA kernel time alone is not a complete pipeline speedup.
- CPU automatic worker selection stays serial for small input, caps workers for mid-size input, and uses available hardware threads only for large input. Explicit CPU worker settings remain available.
- The native score uses starter classroom thresholds. It is an experimental behavioral risk signal, not a ransomware verdict, and it does not create alerts.
- Endpoint-provided samples are bounded and may be absent. Entropy alone is not proof of malicious behavior.
- No multi-node Windows cluster has been verified. Microsoft MPI + CUDA evidence is from this single Windows host.

The synthetic CLI and benchmark generate bytes in memory only. The safe live demo uses ordinary text in a dedicated folder under endpoint-agent/target.
