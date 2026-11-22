# OpenMPI Integration

## 1. Overview

RansomGuard integrates a C++ OpenMPI workload with the Java Master Server through a simulated analysis engine.

The integration demonstrates how Java workers can execute distributed computations using multiple MPI processes.

**Current verified status:** OpenMPI simulation is operational through Ubuntu 24.04 on WSL2, with four MPI processes.

Important: This implementation performs synthetic entropy calculations only. It does not inspect actual endpoint file contents, detect ransomware, or provide CUDA acceleration.

## 2. Architecture

The integration follows this execution flow:

1. Endpoint events are submitted to the Java Master Server through TCP.
2. The Java backend validates and persists the events.
3. AnalysisTaskService creates an analysis task.
4. A Java worker registers and claims the task.
5. SimulatedMpiProcessDetectionEngine serializes the analysis request into JSON.
6. Java launches the Windows-to-WSL MPI launcher.
7. OpenMPI distributes synthetic entropy calculations across MPI processes.
8. MPI aggregates the results and returns one JSON response.
9. Java validates the response and submits it to the backend.
10. The backend persists the completed task result.

## 3. Development Environment

Verified environment:

| Component | Version / Configuration |
|---|---|
| Host OS | Windows 10 Pro for Workstations |
| Linux environment | Ubuntu 24.04 LTS, WSL2 |
| Java | OpenJDK 21 |
| OpenMPI | 4.1.6 |
| GCC / G++ | 13.3.0 |
| CMake | 3.28.3 |
| NVIDIA GPU | RTX A2000 Laptop GPU |

The Linux NVIDIA driver should not be installed inside WSL. CUDA Toolkit support is a separate future integration task.

## 4. Install OpenMPI in Ubuntu WSL2

Update Ubuntu:

```bash
sudo apt update
sudo apt upgrade -y
```

Install the required development packages:

```bash
sudo apt install -y build-essential cmake openmpi-bin libopenmpi-dev nlohmann-json3-dev
```

Verify OpenMPI:

```bash
mpirun --version
mpic++ --version
cmake --version
```

## 5. Project Structure

The MPI project is located at:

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

## 6. MPI JSON Interface

The executable `mpi_json_interface` accepts an analysis request as a JSON line through standard input.

It validates the request and distributes synthetic entropy calculations among MPI ranks.

Current limits:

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

The Windows launcher connects Java's process execution to Ubuntu WSL2.

Windows launcher file:

```text
mpi-wsl-launcher.cmd
```

Contents:

```bat
@echo off
wsl.exe -d Ubuntu-24.04 -- /home/user/ransomguard-mpi/mpi-launcher.sh %*
exit /b %ERRORLEVEL%
```

The Ubuntu launcher:

```bash
#!/bin/bash
exec mpirun "$@"
```

Make it executable:

```bash
chmod +x ~/ransomguard-mpi/mpi-launcher.sh
```

Test the launcher from Windows PowerShell:

```powershell
.\mpi-wsl-launcher.cmd -np 4 /home/user/ransomguard-mpi/build/hello_mpi
```

Note: The launcher paths above reflect the development machine. Other team members must update the WSL distribution, Linux username, and executable path for their own environments.

## 8. Java Integration Configuration

The Java integration uses:

```text
SimulatedMpiProcessDetectionEngine.java
DetectionEngineFactory.java
JsonLineProcessAdapter.java
```

Configure the Java worker in PowerShell:

```powershell
$env:RANSOMGUARD_ANALYSIS_MODE = "OPENMPI_SIMULATED"

$env:RANSOMGUARD_OPENMPI_SIMULATED_LAUNCHER = "D:\PDC Lab Project\Ransomware-Detection-App\mpi-wsl-launcher.cmd"

$env:RANSOMGUARD_OPENMPI_SIMULATED_EXECUTABLE = "/home/user/ransomguard-mpi/build/mpi_json_interface"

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
| Worker processing duration | 472 ms |

## 10. MPI Performance Benchmark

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

The project also retains a separate `OPENMPI` configuration for the native detection-engine adapter.

The distinction is important:

| Configuration | Purpose | Result contract |
|---|---|---|
| OPENMPI_SIMULATED | Current synthetic MPI implementation | SIMULATED, synthetic=true |
| OPENMPI | Separate native process adapter | NATIVE, synthetic=false |

The native adapter must not be described as operational until a genuine native detection engine is implemented, tested, and integrated.

## 12. Current Limitations and Future Work

Current limitations:

1. No actual endpoint file contents are analyzed by the MPI prototype.
2. No ransomware classification or detection is performed.
3. No CUDA kernels are implemented in this MPI prototype.
4. Benchmarking was performed on one machine using WSL2.
5. The Windows launcher contains development-machine-specific paths.

Future work:

1. Integrate Person 2's actual C++/CUDA detection engine.
2. Agree on a common feature and result contract between Java and the native engine.
3. Replace synthetic entropy calculations with real, authorized analysis features.
4. Test CUDA acceleration independently.
5. Evaluate distributed execution across multiple computers.
6. Measure real workload throughput, speedup, and parallel efficiency.

---

**Implementation status:** Java-to-OpenMPI synthetic execution has been compiled, launched, and verified end-to-end. Real ransomware detection and CUDA acceleration remain future integration work.