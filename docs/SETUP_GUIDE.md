# Backend Setup Guide

For a concise fresh-checkout verification sequence, see [TEAMMATE_SETUP.md](TEAMMATE_SETUP.md).

## Requirements

- JDK 21 (the Maven compiler target is Java 21)
- Apache Maven 3.10.1 or compatible
- Windows PowerShell for the examples below

The Java TCP, REST, worker registry, task queue, mock worker, and Java benchmark do not require CUDA, OpenMPI, a native compiler, or an external database server.

## Build and test

From the repository's java-application directory:

    mvn clean verify

Tests use isolated SQLite databases. The build creates target/, which is ignored by Git.

If your terminal defaults to a different JDK, point `JAVA_HOME` at an installed JDK 21 for this PowerShell process only:

    $env:JAVA_HOME = 'C:\Path\To\JDK-21'
    mvn clean verify

From repository root, `scripts/validate-environment.ps1` checks Java/Maven and can verify WSL OpenMPI CPU tools or Windows CUDA/MS-MPI tools. `scripts/build-project.ps1 -NativeBuild MPI` verifies both Maven modules and runs the existing CPU-only WSL/OpenMPI tests. `-NativeBuild CPU` builds native CPU targets. `-NativeBuild WindowsCUDA` or `-NativeBuild WindowsHybrid` builds and tests the host CUDA backend; WindowsHybrid also enables Microsoft MPI and runs its hybrid parity tests. These scripts do not install software or change persistent PATH.

## Windows CUDA and Microsoft MPI

The Windows build scripts discover Maven, Visual Studio C++ tools, CMake, CUDA Toolkit, the visible NVIDIA GPU architecture, and Microsoft MPI from the current terminal and standard installation locations. CUDA Toolkit and the GPU stay on Windows. WSL remains CPU-only for OpenMPI. The script runs an in-memory `--require-cuda` smoke test after building; driver presence by itself is not treated as proof of CUDA execution.

~~~powershell
.\scripts\validate-environment.ps1 -RequireWindowsCuda -RequireWindowsMpi
.\scripts\build-project.ps1 -NativeBuild WindowsHybrid -BuildDirectoryName windows-hybrid-local
~~~

The CMake configuration downloads nlohmann/json 3.12.0 from its official release archive and checks the pinned SHA-256. An existing include directory can be supplied with `-JsonIncludeDirectory` for offline builds. The initial CMake configure therefore needs network access unless that override is provided. The build script does not install tools or change persistent system PATH. It runs Maven `verify` without deleting existing `target/` contents; `-Clean` is an opt-in and clears those generated directories, including any local demo databases/samples stored there.

The hybrid mode requires actual CUDA execution on its selected GPU rank and defaults to one GPU rank. The Java worker is configured before launch:

~~~powershell
$env:RANSOMGUARD_ANALYSIS_MODE = 'MSMPI_CUDA'
$env:RANSOMGUARD_MSMPI_LAUNCHER = (Get-Command mpiexec.exe).Source
$env:RANSOMGUARD_MSMPI_EXECUTABLE = (Resolve-Path 'native\cuda\build\windows-cuda-mpi\Release\rg_mpi_json_worker.exe').Path
$env:RANSOMGUARD_MSMPI_RANKS = '2'
$env:RANSOMGUARD_MSMPI_GPU_RANKS = '1'
~~~

Then launch SimulatedWorkerClient as shown in FINAL_DEMONSTRATION.md. Despite its historical class name, a configured MSMPI_CUDA engine runs the native hybrid worker. The persisted result reports MPI_CUDA only after a selected rank actually used CUDA.

## Run the master server

The existing com.ransomguard.server.MasterServer main class remains the configured entry point. Spring Boot starts HTTP on 127.0.0.1:8080; the managed TCP lifecycle starts the accept loop on a separate thread at 127.0.0.1:5050. The default database is data/ransomguard.db relative to the process working directory. Ctrl+C stops both listeners gracefully.

Configure with RANSOMGUARD_HTTP_ADDRESS, RANSOMGUARD_HTTP_PORT, RANSOMGUARD_TCP_PORT, RANSOMGUARD_DB_PATH, RANSOMGUARD_WORKER_HEARTBEAT_TIMEOUT, RANSOMGUARD_WORKER_SWEEP_INTERVAL_MS, and RANSOMGUARD_TASK_MAX_ATTEMPTS. The defaults are loopback listeners, a 30 second worker timeout, a 5 second sweep interval, and 3 task attempts. Read-only and worker routes remain unauthenticated; Reset Analysis requires an administrator password. Set it for the current PowerShell terminal before starting the server:

~~~powershell
$secureAdminPassword = Read-Host 'Enter a local RansomGuard administrator password' -AsSecureString
$env:RANSOMGUARD_ADMIN_USERNAME = 'admin'
$env:RANSOMGUARD_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new('', $secureAdminPassword).Password
Remove-Variable secureAdminPassword
java -jar target/ransomguard-server-1.0.0.jar
~~~

The password is required for reset and is not stored in the repository. If `RANSOMGUARD_ADMIN_PASSWORD` is unset, reset stays disabled. Keep the service bound to loopback; worker and read-only routes do not yet have authentication.

### Demonstrate Reset Analysis

1. Start the master server with `RANSOMGUARD_ADMIN_PASSWORD` configured as above, then open [http://127.0.0.1:8080/dashboard/](http://127.0.0.1:8080/dashboard/).
2. Start the worker and endpoint agent using the safe procedure in [FINAL_DEMONSTRATION.md](FINAL_DEMONSTRATION.md). Generate harmless activity and wait until its analysis tasks finish.
3. Click **Reset Analysis**, enter the administrator credentials, tick the evidence-preservation confirmation, and submit. The dashboard starts a new active session and refreshes automatically.
4. Confirm active event, alert, task, result, and processing-time counters return to zero. Endpoint and worker rows remain. If work is pending or running, reset returns a conflict and keeps the current session intact; wait for the worker to finish and retry.
5. Generate another harmless batch and verify new results appear while previous evidence remains in SQLite.

## Demonstrate endpoint ingestion and a synthetic worker

In a second PowerShell terminal from java-application, get the dependency classpath and send a harmless sample batch:

    mvn dependency:build-classpath "-Dmdep.outputFile=target/dependency-classpath.txt"
    $dependencyClasspath = (Get-Content target/dependency-classpath.txt -Raw).Trim()
    java -cp "target/classes;$dependencyClasspath" com.ransomguard.client.EndpointClient --batch

Run a local synthetic worker against the master's REST API:

    java -cp "target/classes;$dependencyClasspath" com.ransomguard.worker.SimulatedWorkerClient http://127.0.0.1:8080 demo-worker 500 --once

The worker registers, heartbeats, claims eligible work, and submits a result labelled SIMULATED, synthetic: true, detectionPerformed: false. It does not inspect or modify files and does not create an alert.

## Optional native CPU worker

`native/cuda` can build a CPU-only native worker on a system with CMake 3.24+ and a C++17 compiler. The JSON worker uses the pinned CMake-managed nlohmann/json release, so a clean checkout does not depend on a package installed in WSL or on another machine:

    cmake -S native/cuda -B native/cuda/build/cpu-only -DRG_ENABLE_CUDA=OFF -DRG_BUILD_JSON_WORKER=ON
    cmake --build native/cuda/build/cpu-only --config Release

This native CPU worker is a real implementation mode and uses the existing C ABI without CUDA. For a CPU-only integrated demo, build it on Windows with `scripts/build-project.ps1 -NativeBuild CPU -BuildDirectoryName windows-cpu-demo`, then configure the Java worker with the `PROCESS` mode and `--cpu-workers 1` as shown in [FINAL_DEMONSTRATION.md](FINAL_DEMONSTRATION.md). It must be described as CPU execution, not GPU or MPI execution.

The Windows host CUDA and Microsoft MPI build is covered above. From PowerShell, the separate WSL CPU-only build can be run against the mounted workspace without embedding a machine-specific path:

    $repo = (Resolve-Path '.').Path
    $linuxRepo = (wsl.exe -d Ubuntu-24.04 -- wslpath -a $repo).Trim()
    wsl.exe -d Ubuntu-24.04 -- bash -lc "cmake -S '$linuxRepo/native/cuda' -B '$linuxRepo/native/cuda/build/cpu-only' -DRG_ENABLE_CUDA=OFF && cmake --build '$linuxRepo/native/cuda/build/cpu-only' --config Release"

On Windows, pass the generated `.exe` path as one JSON argument token. A WSL/Linux build can be invoked by Windows Java through WSL. From the repository root, derive the path for the current checkout:

    $env:RANSOMGUARD_ANALYSIS_MODE = 'PROCESS'
    $repoRoot = (Resolve-Path '.').Path
    $linuxRepoRoot = (wsl.exe -d Ubuntu-24.04 -- wslpath -a $repoRoot).Trim()
    $nativeWorker = "$linuxRepoRoot/native/cuda/build/cpu-only/rg_json_worker"
    $env:RANSOMGUARD_ANALYSIS_COMMAND_JSON = ConvertTo-Json -InputObject @('wsl.exe', '-d', 'Ubuntu-24.04', '--', $nativeWorker) -Compress
    java -cp "target/classes;$dependencyClasspath" com.ransomguard.worker.SimulatedWorkerClient http://127.0.0.1:8080 native-cpu-worker 1000 --once

The native worker uses only Base64 samples present in the bounded task request. It does not open event paths. Its CPU/GPU backend, experimental score, and reasons are returned in the stored task result; it does not persist alerts. Treat its score as an uncalibrated academic signal. CUDA mode requires a separately verified Toolkit build.

## Optional native MPI worker

The repository-managed OpenMPI worker is built from the existing native C ABI. Ubuntu/WSL requires CMake 3.24+, a C++17 compiler, and OpenMPI development files. CMake fetches the pinned nlohmann/json source into the local build tree. Do not copy prebuilt binaries from another WSL distribution. From the repository root inside Ubuntu/WSL:

```bash
bash native/mpi/tests/run_mpi_tests.sh
```

This builds the CPU reference plus real and synthetic MPI workers in `native/cuda/build/mpi-cpu`, then tests 1/2/4 ranks, CPU parity, uneven/empty input, configured limits, invalid requests, launcher failure, and the preserved synthetic contract. The build is CPU-only and does not require CUDA.

For a Windows Java worker that invokes OpenMPI in WSL, configure these values in the same PowerShell session before starting the worker. Run from the repository root so the current checkout path can be converted:

```powershell
$env:RANSOMGUARD_ANALYSIS_MODE = 'OPENMPI'
$env:RANSOMGUARD_OPENMPI_LAUNCHER = 'wsl.exe'
$env:RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON = '["-d","Ubuntu-24.04","--","mpirun"]'
$repoRoot = (Resolve-Path '.').Path
$linuxRepoRoot = (wsl.exe -d Ubuntu-24.04 -- wslpath -a $repoRoot).Trim()
$env:RANSOMGUARD_OPENMPI_EXECUTABLE = "$linuxRepoRoot/native/cuda/build/mpi-cpu/rg_mpi_json_worker"
$env:RANSOMGUARD_OPENMPI_RANKS = '4'
$env:RANSOMGUARD_ANALYSIS_TIMEOUT = 'PT30S'
```

`OPENMPI` returns native CPU analysis metadata. `OPENMPI_SIMULATED` remains a separately labelled synthetic mode and never claims detection. Both use the bounded Java process adapter and its timeout/output limits. See [native/mpi/README.md](../native/mpi/README.md) for the exact partition and result contract.

Run an actual native process benchmark on the same generated endpoint-style sample batch with:

```bash
python3 native/mpi/tests/benchmark_mpi.py
```

This measures CPU serial, CPU parallel, and MPI 1/2/4 rank process times. It includes MPI start and shutdown. GPU and MPI+CUDA are not part of this CPU-only comparison.

## REST API

Try the routes listed in API_SPECIFICATION.md. For example:

    Invoke-RestMethod http://127.0.0.1:8080/api/v1/health
    Invoke-RestMethod 'http://127.0.0.1:8080/api/v1/tasks?status=PENDING&limit=50&offset=0'
    Invoke-RestMethod http://127.0.0.1:8080/api/v1/statistics

List routes accept limit (default 50, valid 1..1000) and non-negative offset. Worker and task routes are also documented in the API specification.

## Benchmark

The Java benchmark uses temporary databases, synthetic JSON input, and deterministic CPU hashing. It does not create files, perform ransomware detection, or use MPI/CUDA. Example:

    java -cp "target/classes;$dependencyClasspath" com.ransomguard.benchmark.BackendBenchmark --tasks=100 --workers=4 --iterations=100000 --trials=3

The output includes per-trial timing, throughput, average persisted processing duration, mean speedup, and parallel efficiency. Record new results with their machine and JDK details; do not generalize one local run to native MPI/GPU performance. See [performance-benchmarks.md](performance-benchmarks.md) for the historical Java measurements and [native-analysis-benchmarks.md](native-analysis-benchmarks.md) for the new native CPU/MPI comparison.

## Database location and test isolation

Start from java-application to use java-application/data/ransomguard.db. The system property ransomguard.db.path or RANSOMGUARD_DB_PATH can override it. API integration tests use unique temporary SQLite databases, not this default database.

For the verified end-to-end endpoint → SQLite → Java worker → real MPI demonstration using a newly created safe monitor directory, follow [FINAL_DEMONSTRATION.md](FINAL_DEMONSTRATION.md). It includes startup, sample generation, API/dashboard checks, and Ctrl+C shutdown order.
