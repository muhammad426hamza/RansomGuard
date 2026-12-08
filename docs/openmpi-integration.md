# OpenMPI Integration

## 1. Overview

RansomGuard supports separate simulated and native C++ OpenMPI workers through the Java Master Server.

The integration demonstrates how Java workers can execute distributed computations using multiple MPI processes.

**Earlier verified status:** The Java `OPENMPI_SIMULATED` worker launched the external MPI JSON executable through Ubuntu 24.04 on WSL2 with four MPI processes and persisted a completed task. Its response was explicitly `SIMULATED`, `synthetic=true`, and `detectionPerformed=false`. This comparison mode remains available.

The original prototype source was copied into `native/mpi/src/mpi_json_interface.cpp`; its WSL build directory and binaries were not copied. A separate repository-managed `rg_mpi_json_worker` now analyzes bounded endpoint-provided samples through the existing C ABI. Both modes are distinct and explicitly labelled.

The native mode analyzes only Base64 samples already included in Java task input. It never opens endpoint paths. Its experimental risk signal is not a malware verdict and does not create alerts. The repository-managed OpenMPI worker uses the native CPU reference. A separate Windows MS-MPI mode supports a bounded CUDA hybrid; see [CUDA_INTEGRATION.md](CUDA_INTEGRATION.md).

For current repository-managed OpenMPI build, testing, and launch commands, use [native/mpi/README.md](../native/mpi/README.md). The original external-project examples below are historical background; the Windows configuration uses paths derived from the current checkout.

## 2. Architecture

The integration follows this execution flow:

1. Endpoint events are submitted to the Java Master Server through TCP.
2. The Java backend validates and persists the events.
3. AnalysisTaskService creates an analysis task.
4. A Java worker registers and claims the task.
5. The configured Java detection engine serializes the analysis request into JSON.
6. Java launches the selected native worker through WSL/OpenMPI or Windows MS-MPI.
7. The real `OPENMPI` mode partitions bounded endpoint samples across CPU ranks; `OPENMPI_SIMULATED` runs a separate synthetic workload.
8. MPI aggregates the results and returns one JSON response.
9. Java validates the response and submits it to the backend.
10. The backend persists the completed task result.

## 3. Development Environment

Verified environment:

| Component | Version / Configuration |
|---|---|
| Host OS | Windows 11 |
| Linux environment | Ubuntu 24.04 LTS, WSL2 |
| Java | Eclipse Temurin 21.0.13 |
| OpenMPI | 4.1.6 |
| GCC / G++ | 13.3.0 |
| CMake | 3.28.3 |
| NVIDIA GPU | RTX A2000 Laptop GPU |

The Linux NVIDIA driver and CUDA Toolkit are not installed inside WSL. This guide intentionally describes the CPU-only OpenMPI path. The verified Windows-host CUDA and Microsoft MPI hybrid path is documented separately in [CUDA_INTEGRATION.md](CUDA_INTEGRATION.md).

## 4. Install OpenMPI in Ubuntu WSL2

Update Ubuntu:

```bash
sudo apt update
sudo apt upgrade -y
```

Install the required development packages:

```bash
sudo apt install -y build-essential cmake openmpi-bin libopenmpi-dev
```

Verify OpenMPI:

```bash
mpirun --version
mpic++ --version
cmake --version
```

## 5. Project Structure

The separate MPI project was found at this external WSL path for the integration check; it is not part of the repository:

```text
~/ransomguard-mpi/
|
|-- CMakeLists.txt
|-- hello_mpi.cpp
|-- distributed_analysis.cpp
|-- mpi_json_interface.cpp
|-- mpi-launcher.sh
|
`-- build/
    |-- hello_mpi
    |-- distributed_analysis
    `-- mpi_json_interface
```

### Build the MPI programs

From Ubuntu:

```bash
cd ~/ransomguard-mpi
cmake -S . -B build
cmake --build build -j4
```

Test four MPI processes:

```bash
mpirun -np 4 ./build/hello_mpi
```

Run the synthetic distributed entropy benchmark:

```bash
mpirun -np 4 ./build/distributed_analysis
```

## 6. Historical synthetic MPI JSON interface

The original external executable `mpi_json_interface` accepted a synthetic request as a JSON line through standard input. It is retained here as historical prototype context; use the repository-managed worker in `native/mpi/README.md` for the current native event/sample contract.

It validates the request and distributes synthetic entropy calculations among MPI ranks.

Prototype limits:

- Maximum request size: 1 MiB.
- Maximum input events: 256.
- Synthetic sample size: 100,000 bytes per event.
- MPI rank count: configurable, with Java configuration allowing 1–256 ranks.

The program returns a single JSON response line through standard output.

Example response:

```json
{
  "schemaVersion": 1,
  "analysisMode": "SIMULATED",
  "engine": "mpi-entropy",
  "detectionPerformed": false,
  "synthetic": true,
  "output": {
    "classification": "SYNTHETIC_SIMULATION",
    "inputEventCount": 1,
    "processedTasks": 1,
    "combinedEntropy": 7.99999889177352,
    "mpiProcesses": 4,
    "executionTimeSeconds": 0.000321607,
    "message": "Synthetic MPI entropy workload only. Endpoint file contents were not analyzed and no ransomware detection was performed."
  }
}
```

## 7. Windows-to-WSL Launcher

The Windows launcher connects Java's process execution to Ubuntu WSL2. The Java factory can pass launcher arguments as a JSON string array, so a separate `.cmd` wrapper is optional.

Windows launcher file:

```text
mpi-wsl-launcher.cmd
```

Contents:

```bat
@echo off
wsl.exe -d Ubuntu-24.04 -- mpirun %*
exit /b %ERRORLEVEL%
```

The wrapper starts OpenMPI directly; no separate Linux launcher script is needed.

Test the launcher from Windows PowerShell:

```powershell
.\mpi-wsl-launcher.cmd -np 4 /path/to/hello_mpi
```

Replace the WSL distribution and executable path with values available on the local machine.

## 8. Java Integration Configuration

The Java integration uses:

```text
SimulatedMpiProcessDetectionEngine.java
DetectionEngineFactory.java
JsonLineProcessAdapter.java
```

Configure the Java worker in PowerShell. From the repository root, this example derives the WSL path for the current checkout:

```powershell
$env:RANSOMGUARD_ANALYSIS_MODE = "OPENMPI_SIMULATED"

$env:RANSOMGUARD_OPENMPI_SIMULATED_LAUNCHER = "wsl.exe"

$env:RANSOMGUARD_OPENMPI_SIMULATED_LAUNCHER_ARGS_JSON = '["-d","Ubuntu-24.04","--","mpirun"]'

$repoRoot = (Resolve-Path '.').Path
$linuxRepoRoot = (wsl.exe -d Ubuntu-24.04 -- wslpath -a $repoRoot).Trim()
$env:RANSOMGUARD_OPENMPI_SIMULATED_EXECUTABLE = "$linuxRepoRoot/native/cuda/build/mpi-cpu/rg_mpi_synthetic_worker"

$env:RANSOMGUARD_OPENMPI_RANKS = "4"
```

These environment variables must be set in the same PowerShell session that launches the Java worker.

Start the worker from the Java application directory:

```powershell
mvn -q exec:java "-Dexec.mainClass=com.ransomguard.worker.SimulatedWorkerClient" "-Dexec.args=http://127.0.0.1:8080 mpi-mpi-worker 1000 --once" "-Dexec.classpathScope=runtime"
```

The worker registers with the Master Server, claims an available task, invokes the MPI process, and submits the result.

## 9. Verified End-to-End Test

The following integration was successfully tested:

- A synthetic endpoint event was submitted through TCP port 5050.
- The Java backend persisted the event and created an analysis task.
- The Java worker registered and claimed the task.
- The worker launched the MPI JSON interface through WSL2.
- Four MPI processes performed the synthetic entropy workload.
- The Java worker submitted the result.
- The backend persisted the result with status COMPLETED.

Verified task result:

| Field | Value |
|---|---|
| Analysis mode | SIMULATED |
| Engine | mpi-entropy |
| MPI processes | 4 |
| Input events | 1 |
| Processed tasks | 1 |
| Synthetic | true |
| Detection performed | false |
| Worker processing duration | 560 ms |

## 10. MPI Performance Benchmark

The table below is retained from an earlier recorded run and was not reproduced during the 2026-12-02 integration smoke test. The current smoke test checked that four ranks processed a small synthetic request; it is not a benchmark and contributes no new speedup or efficiency claim.

A separate synthetic benchmark used:

- 256 tasks.
- 500,000 bytes per task.
- 128,000,000 bytes of generated sample data per run.
- Five trials for each MPI process count.

Measured results:

| MPI processes | Average execution time | Speedup | Parallel efficiency |
|---:|---:|---:|---:|
| 1 | 0.07415590 s | 1.0000x | 100% |
| 2 | 0.03970832 s | 1.8675x | 93.38% |
| 4 | 0.02321424 s | 3.1944x | 79.86% |

These measurements were obtained on one WSL2 machine, not a multi-computer cluster.

The benchmark measures synthetic CPU entropy calculations. It does not represent real ransomware detection performance or CUDA performance.

## 11. Native MPI Integration Boundary

The Java `OPENMPI` configuration now invokes the repository-managed native worker. The real mode is covered by the `DetectionEngineTest` MPI integration test when launcher and executable environment variables are set.

The distinction is important:

| Configuration | Purpose | Result contract |
|---|---|---|
| OPENMPI_SIMULATED | Synthetic MPI comparison worker | SIMULATED, synthetic=true, detectionPerformed=false |
| OPENMPI | Real native C ABI sample processing distributed across MPI CPU ranks | NATIVE, synthetic=false, detectionPerformed=true |

See [native/mpi/README.md](../native/mpi/README.md) for the request bounds, process contract, portable build, launcher options, and current CUDA boundary.

## 12. Current Limitations and Future Work

Current limitations:

1. Endpoint sample collection is disabled by default and currently has no baseline entropy field, so entropy-delta indicators are usually absent.
2. The default native risk thresholds are classroom starters and are not calibrated; the result is not a ransomware verdict.
3. The OpenMPI worker in this guide uses CPU-only ranks. The separate Windows Microsoft MPI worker supports required CUDA ranks and is covered in CUDA_INTEGRATION.md.
4. The Java-to-MPI integration was exercised on one Windows/WSL2 machine, not a multi-computer cluster.
5. Windows-to-WSL command values in the example must be adapted to each user's drive, WSL distribution, and build folder.

Future work:

1. Run the live endpoint-to-result demo with the Windows MSMPI_CUDA engine and the dedicated safe endpoint-agent folder.
2. Test the Windows CUDA/MS-MPI toolchain on a second team member's machine or a real multi-node cluster.
3. Calibrate thresholds with labeled benign and harmless synthetic activity; keep alerts behind an agreed policy.

---

## 13. Repository-managed MPI verification (2026-12-02)

The shared build now has `RG_ENABLE_MPI=ON`, which adds `rg_mpi_json_worker` and `rg_mpi_synthetic_worker` beside the native library. The real worker validates version 1 tasks on rank 0, partitions event descriptors and sample bytes using `MPI_Scatterv`, calls `rg_compute_entropy_batch_cpu` with one local thread per rank, reduces activity counts, gathers compact feature rows with `MPI_Gatherv`, and invokes `rg_score_activity_window` once on the root rank. One-rank, two-rank, and four-rank outputs matched CPU feature rows, activity metrics, and risk results. Uneven tasks and more ranks than tasks were also exercised.

The Java process adapter accepts optional `RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON` so `wsl.exe -d Ubuntu-24.04 -- mpirun` can be launched without shell parsing. A Java JUnit integration test successfully called the actual WSL OpenMPI executable and received a NATIVE result with one endpoint sample. The adapter timeout test also verifies termination of an over-time process.

The focused native suite command is `bash native/mpi/tests/run_mpi_tests.sh` from Ubuntu/WSL. It covers CPU parity, ranks 1/2/4, uneven partitions, empty input, maximum event count, maximum sample size, malformed and invalid input, missing-worker failure, and the separate synthetic result contract. Performance timings are recorded in `docs/PERFORMANCE_BENCHMARKS.md`; the historical synthetic benchmark table above remains a separate prior workload.
