# RansomGuard Safe Windows CUDA + MS-MPI Demonstration

This guide runs the integrated Windows-host path with a harmless file in a new, dedicated endpoint-agent/target directory:

Endpoint agent → loopback TCP → SQLite → durable task → Java worker → two Microsoft MPI ranks (one required CUDA rank) → persisted result API/dashboard.

It does not modify user files, perform encryption, or create alerts. All native scoring is experimental and is not a malware verdict. CUDA Toolkit and MS-MPI run on Windows; the separate WSL OpenMPI build remains CPU-only.

## Prerequisites

- Windows 11, Java 21, and Maven 3.x available in the current PowerShell terminal.
- CMake 3.24+ and a Visual Studio C++ x64 toolchain for native Windows builds.
- For the primary run: Windows CUDA Toolkit, a visible compatible NVIDIA GPU/driver, Microsoft MPI, and Python 3.
- Network access on the first CMake configure to fetch the pinned nlohmann/json archive. Offline machines can pass an existing include directory with `-JsonIncludeDirectory`.
- Git and Node.js are only needed for the optional JavaScript syntax check.

The scripts discover standard installations, print missing prerequisites, and do not install tools or change system PATH. CUDA must be on the Windows host; this demonstration does not need a CUDA Toolkit or Linux driver in WSL.

## 1. Build and validate

From repository root in PowerShell:

~~~powershell
.\scripts\validate-environment.ps1 -RequireWindowsCuda -RequireWindowsMpi
.\scripts\build-project.ps1 -NativeBuild WindowsHybrid -BuildDirectoryName windows-demo-hybrid
~~~

The hybrid build verifies both Java modules, compiles CUDA and Microsoft MPI targets, runs CTest and MPI/CUDA parity tests, runs an in-memory `rg_json_worker --require-cuda` request, and runs the Java-to-MSMPI_CUDA adapter test. The successful CUDA smoke response must report `execution.backend=CUDA`. The script discovers the installed GPU architecture with `nvidia-smi`; this makes the generated binary target the visible GPU rather than assuming compute capability 8.6.

The build script runs Maven `verify` without cleaning existing target directories. Do not pass `-Clean` when the ignored `java-application/target` or `endpoint-agent/target` folders contain demo databases, safe samples, or other artifacts you need to keep; Maven clean removes those generated directories.

## 2. Start the master server

Use a new database file under the ignored Java target directory. In PowerShell terminal 1:

~~~powershell
$demoId = [guid]::NewGuid().ToString('N')
$db = Join-Path (Resolve-Path 'java-application/target').Path ("safe-cuda-demo-$demoId.db")
$env:RANSOMGUARD_HTTP_ADDRESS = '127.0.0.1'
$env:RANSOMGUARD_HTTP_PORT = '18080'
$env:RANSOMGUARD_TCP_PORT = '15050'
$env:RANSOMGUARD_DB_PATH = $db
$secureAdminPassword = Read-Host 'Enter a local RansomGuard administrator password' -AsSecureString
$env:RANSOMGUARD_ADMIN_USERNAME = 'admin'
$env:RANSOMGUARD_ADMIN_PASSWORD = [System.Net.NetworkCredential]::new('', $secureAdminPassword).Password
Remove-Variable secureAdminPassword
Write-Host "Isolated demo DB: $db"
java -jar java-application/target/ransomguard-server-1.0.0.jar
~~~

Wait for HTTP and TCP listeners to report their loopback ports. Check readiness:

~~~powershell
Invoke-RestMethod 'http://127.0.0.1:18080/api/v1/health'
~~~

The response should report status, database, TCP, workerRegistry, and taskQueue as UP. Set the local administrator password before startup; without it, the Reset Analysis action remains disabled.

## 3. Start the native Windows hybrid worker

In PowerShell terminal 2, build the runtime classpath and configure the actual MS-MPI/CUDA worker:

~~~powershell
Push-Location java-application
mvn dependency:build-classpath '-Dmdep.outputFile=target/dependency-classpath.txt' -DincludeScope=runtime
Pop-Location
$dependencies = (Get-Content 'java-application/target/dependency-classpath.txt' -Raw).Trim()
$build = (Resolve-Path 'native/cuda/build/windows-demo-hybrid/Release').Path
$mpiLauncher = (Get-Command mpiexec.exe).Source
$mpi = Split-Path -Parent $mpiLauncher
$cuda = $env:CUDA_PATH
if ([string]::IsNullOrWhiteSpace($cuda)) {
    $cuda = (Get-ChildItem (Join-Path $env:ProgramFiles 'NVIDIA GPU Computing Toolkit\CUDA') -Directory |
        Sort-Object Name -Descending | Select-Object -First 1).FullName
}
$env:PATH = "$cuda\bin;$build;$mpi;$env:PATH"
$env:RANSOMGUARD_ANALYSIS_MODE = 'MSMPI_CUDA'
$env:RANSOMGUARD_ANALYSIS_TIMEOUT = 'PT2M'
$env:RANSOMGUARD_MSMPI_LAUNCHER = $mpiLauncher
$env:RANSOMGUARD_MSMPI_EXECUTABLE = Join-Path $build 'rg_mpi_json_worker.exe'
$env:RANSOMGUARD_MSMPI_RANKS = '2'
$env:RANSOMGUARD_MSMPI_GPU_RANKS = '1'
java -cp "java-application/target/classes;$dependencies" com.ransomguard.worker.SimulatedWorkerClient 'http://127.0.0.1:18080' 'demo-msmpi-cuda-worker' 300
~~~

The Java class retains its historical SimulatedWorkerClient name, but this configuration invokes the real native MPI worker. It should register and remain polling for a task. The selected GPU rank must return CUDA or fail; it must not silently fall back to CPU.

## 4. Start the endpoint agent in a safe folder

In PowerShell terminal 3, create a new monitor directory and configuration only under the ignored endpoint-agent/target path:

~~~powershell
$demoId = [guid]::NewGuid().ToString('N')
$target = (Resolve-Path 'endpoint-agent/target').Path
$monitor = Join-Path $target "safe-cuda-demo-$demoId"
$config = Join-Path $target "safe-cuda-demo-$demoId.properties"
New-Item -ItemType Directory -Path $monitor | Out-Null
$monitorProperty = $monitor.Replace('\', '/')
@("monitor.directory=$monitorProperty", 'agent.id=RG-CUDA-DEMO-01', 'server.host=127.0.0.1', 'server.port=15050', 'server.tls=false', 'processing.threads=2', 'queue.capacity=128', 'batch.size=4', 'sample.maxBytes=256') | Set-Content -LiteralPath $config -Encoding ASCII
Write-Host "Safe monitor folder: $monitor"
java -jar endpoint-agent/target/endpoint-agent-1.0.0.jar $config
~~~

Wait for the endpoint hello to be acknowledged and for the agent to report the dedicated directory.

## 5. Generate harmless activity and verify

Use the monitor path printed by terminal 3 in terminal 4:

~~~powershell
$monitor = 'PASTE-THE-PRINTED-SAFE-MONITOR-PATH-HERE'
$file = Join-Path $monitor 'benign-demo.txt'
Set-Content -LiteralPath $file -Value 'RansomGuard harmless Windows CUDA integration sample.' -Encoding UTF8
Add-Content -LiteralPath $file -Value 'Ordinary text only; no encryption or destructive file activity.' -Encoding UTF8
~~~

Wait for the endpoint batch ACK and worker task completion. Query the result-only endpoint and dashboard:

~~~powershell
$results = Invoke-RestMethod 'http://127.0.0.1:18080/api/v1/analysis-results?limit=10&offset=0'
$tasks = Invoke-RestMethod 'http://127.0.0.1:18080/api/v1/tasks?limit=10&offset=0'
$events = Invoke-RestMethod 'http://127.0.0.1:18080/api/v1/events?limit=20&offset=0'
$alerts = Invoke-RestMethod 'http://127.0.0.1:18080/api/v1/alerts?limit=10&offset=0'
Invoke-WebRequest 'http://127.0.0.1:18080/dashboard/index.html' -UseBasicParsing
if (($results | ConvertTo-Json -Depth 32) -match 'sampleBase64|inputJson|payloadJson') {
    throw 'Public result response unexpectedly contains a sample-bearing field.'
}
if (($tasks | ConvertTo-Json -Depth 16) -match 'sampleBase64|inputJson') {
    throw 'Read-only task listing unexpectedly contains task input JSON.'
}
foreach ($event in $events.items) {
    $payload = ConvertFrom-Json -InputObject $event.payloadJson
    if ($payload.PSObject.Properties.Name -contains 'sampleBase64') {
        throw "Event $($event.id) unexpectedly contains sample bytes."
    }
}
$results | ConvertTo-Json -Depth 12
~~~

Inspect the real execution evidence returned by the result:

~~~powershell
$results.items | ForEach-Object { $_.result.output.execution } | Format-List backend,mpiRanks,requestedGpuRanks,activeGpuRanks,rankWork
~~~

The hybrid result must report `MPI_CUDA`, two ranks, one requested/active GPU rank, and rank work showing the GPU rank used `CUDA`. Result and read-only task views omit sample-bearing fields; event `payloadJson` remains sanitized JSON metadata and must not contain `sampleBase64`. The dashboard is [http://127.0.0.1:18080/dashboard/index.html](http://127.0.0.1:18080/dashboard/index.html). The alerts list is empty unless an agreed detector has explicitly persisted an alert. Event grouping, file-watcher timing, task count, and measured duration may differ on each run.

## 6. Reset the analysis session and verify new work

Open the dashboard at [http://127.0.0.1:18080/dashboard/index.html](http://127.0.0.1:18080/dashboard/index.html). Wait until its completed result is visible and no tasks are pending, assigned, or running. Click **Reset Analysis**, enter the administrator credentials, confirm that the prior session is retained, and submit. The dashboard refreshes on success. Active session events, alerts, tasks, results, and average processing time should be zero; endpoint and worker registrations remain. If reset returns `409 ANALYSIS_RESET_BLOCKED`, wait for active tasks to finish and retry.

Generate a second harmless event using the existing safe monitor directory:

~~~powershell
Add-Content -LiteralPath (Join-Path $monitor 'benign-demo.txt') -Value 'Second benign RansomGuard analysis session.' -Encoding UTF8
~~~

Wait for the endpoint ACK and worker result. Refresh the dashboard or query `/api/v1/analysis-results` and `/api/v1/statistics`; the new session should show the new result and non-zero event/task counts. The reset response reports `previousEvidencePreserved: true`; historical rows remain in the SQLite database while current dashboard queries stay scoped to the new session. No app restart is required.

## 7. Shut down and check ports

After the agent has acknowledged its current batch, press Ctrl+C in terminal 2 (worker), terminal 3 (endpoint agent), then terminal 1 (master). The worker marks itself offline. On shutdown, the endpoint agent stops watching and gives queued events up to 10 seconds to receive ACKs; if the drain times out, it warns that unacknowledged in-memory events may be lost. Spring Boot logs graceful HTTP shutdown while the TCP lifecycle closes. Verify ports 18080 and 15050 are no longer listening:

~~~powershell
Get-NetTCPConnection -LocalPort 18080,15050 -State Listen -ErrorAction SilentlyContinue
~~~

Generated demo files and the isolated database remain under ignored target directories for inspection. No cleanup command removes them. The native risk score remains an experimental signal; a harmless demo result or high entropy is not evidence of ransomware.

## CPU-only fallback

Use this path when the presentation machine has no CUDA-capable GPU or no Windows CUDA Toolkit. It uses the same endpoint, TCP, SQLite, task queue, Java worker, result API, and dashboard flow, but calls the real native C ABI on one CPU thread. It is not CUDA or MPI evidence.

Build the native CPU worker without enabling CUDA or MPI:

~~~powershell
.\scripts\build-project.ps1 -NativeBuild CPU -BuildDirectoryName windows-demo-cpu
~~~

In the worker terminal, use the generated executable and force the serial CPU backend:

~~~powershell
Push-Location java-application
mvn dependency:build-classpath '-Dmdep.outputFile=target/dependency-classpath.txt' -DincludeScope=runtime
Pop-Location
$dependencies = (Get-Content 'java-application/target/dependency-classpath.txt' -Raw).Trim()
$worker = (Resolve-Path 'native/cuda/build/windows-demo-cpu/Release/rg_json_worker.exe').Path
$env:PATH = "$(Split-Path -Parent $worker);$env:PATH"
$env:RANSOMGUARD_ANALYSIS_MODE = 'PROCESS'
$env:RANSOMGUARD_ANALYSIS_COMMAND_JSON = ConvertTo-Json -InputObject @($worker, '--cpu-workers', '1') -Compress
$env:RANSOMGUARD_ANALYSIS_TIMEOUT = 'PT30S'
java -cp "java-application/target/classes;$dependencies" com.ransomguard.worker.SimulatedWorkerClient 'http://127.0.0.1:18080' 'demo-cpu-worker' 300
~~~

Run the same isolated server and safe endpoint steps above. Expected result metadata is `analysisMode=NATIVE`, `synthetic=false`, and `execution.backend=CPU_SERIAL`. The dashboard displays that CPU result. No GPU rank is requested. If no C++ compiler is available either, use the separately labelled Java mock worker from [SETUP_GUIDE.md](SETUP_GUIDE.md); that path is synthetic and does not perform native analysis.

## Troubleshooting

- **A port is already occupied:** inspect `Get-NetTCPConnection -LocalPort 18080,15050 -State Listen`. Choose unused loopback ports by changing the HTTP/TCP environment variables in the server terminal, and update the worker URL and endpoint port to match.
- **CUDA configure/build fails:** rerun `validate-environment.ps1 -RequireWindowsCuda`; check that it reports the intended Toolkit and GPU compute capability. Ensure the installed Visual Studio C++ toolchain is supported by that Toolkit. The final worker smoke test uses `--require-cuda` and fails instead of silently accepting CPU fallback.
- **The CUDA smoke test reports no device:** verify the Windows NVIDIA driver and `nvidia-smi`. Use the CPU-only fallback if the presentation machine cannot run a CUDA kernel.
- **CMake cannot fetch the JSON dependency:** allow access to the pinned upstream release URL or pass `-JsonIncludeDirectory` with an existing directory containing `nlohmann/json.hpp`.
- **MPI reports no ranks or no GPU rank:** keep the example at two ranks and one GPU rank. This workstation has one GPU; do not request multiple concurrent GPU ranks for the demo.
- **The worker remains idle:** check `/api/v1/health`, the endpoint ACK, and `/api/v1/tasks?limit=10&offset=0`; only file-activity events create analysis tasks.
- **The dashboard has no result row:** check that the worker is configured with the intended mode, that its task completed, and that `/api/v1/analysis-results` returns a row.
- **A test or demo fails:** stop the worker, agent, and server in the order above. Keep the generated isolated database and logs for diagnosis rather than running Maven `clean`.
