# RansomGuard — Person 1: endpoint and dashboard

Person 1 owns filesystem collection, parallel event processing, TCP client and dashboard. Person 3 owns the master, persistence, REST APIs, task dispatch and distributed integration. No CUDA/MPI or server Java source was changed.

## Architecture

```text
Dedicated synthetic test directory
  -> WatchService / recursive snapshot reconciliation
  -> bounded FIFO queue (blocking backpressure)
  -> fixed thread pool (Callable + Future, ordered results)
  -> JSON batches (up to 16 events)
  -> TCP client (same batch retried until matching ACK)
  -> existing master -> SQLite -> analysis tasks -> distributed worker / CUDA integration
                         -> existing REST API -> browser dashboard
```

## Windows (PowerShell)

Install JDK 21 and Maven, then open the repository root in VS Code. Open three terminals.

Terminal 1 — master:

```powershell
cd java-application
mvn clean test package
java -jar target/ransomguard-server-1.0.0.jar
```

Terminal 2 — endpoint:

```powershell
cd endpoint-agent
New-Item -ItemType Directory -Force test-directory | Out-Null
mvn clean test package
java -jar target/endpoint-agent-1.0.0.jar config/agent.properties
```

Terminal 3 — benign filesystem events (start in repository root):

```powershell
cd endpoint-agent
New-Item -ItemType Directory -Force test-directory/documents | Out-Null
Start-Sleep -Seconds 1
Set-Content test-directory/documents/demo.txt 'Synthetic lab file'
Start-Sleep -Seconds 1
Add-Content test-directory/documents/demo.txt 'Benign change'
Start-Sleep -Seconds 1
Remove-Item test-directory/documents/demo.txt
```

Open `http://127.0.0.1:8080/dashboard/index.html`. Check real events and ACKs; the alert list may be empty. The dashboard is hosted by the existing Spring Boot static resource handler.

## Linux (Bash)

From the repository root, start the master in terminal 1:

```bash
cd java-application
mvn clean test package
java -jar target/ransomguard-server-1.0.0.jar
```

Terminal 2:

```bash
cd endpoint-agent
mkdir -p test-directory
mvn clean test package
java -jar target/endpoint-agent-1.0.0.jar config/agent.properties
```

Terminal 3 (from repository root):

```bash
cd endpoint-agent
mkdir -p test-directory/documents
sleep 1
printf 'Synthetic lab file\n' > test-directory/documents/demo.txt
sleep 1
printf 'Benign change\n' >> test-directory/documents/demo.txt
sleep 1
rm test-directory/documents/demo.txt
```

Stop processes with Ctrl+C. Paths in config are relative to the endpoint working directory. Use a dedicated synthetic folder only, not personal data, home directories, system drives or shared writable folders. Config rejects filesystem roots and home/ancestor roots. Assign each agent a unique ID.

## Class responsibilities

| Class | Purpose |
|---|---|
| DirectoryMonitor | Monitor interface and lifecycle |
| WatchServiceManager | Registers directories and maps WatchKeys |
| RecursiveDirectoryMonitor | Initial snapshot, recursive registration, direct events and rescan recovery |
| FileEvent | Immutable observation and sample metadata |
| FileEventCollector | Relative-path conversion and queue submission |
| EventProcessingQueue | Bounded FIFO, blocks on saturation |
| EventProcessor | Optional bounded sample processing as Callable |
| ParallelEventManager | ExecutorService, Future result ordering |
| AgentConfig | Configuration loading and limits |
| EventBatchSerializer | Existing server-compatible v1 JSON |
| SocketClient | TCP/TLS, ACK validation, exponential retry |
| EndpointAgent | Entry point and orchestration |

## Person 3 integration and protocol

See `../docs/PERSON1_INTEGRATION.md`. This implementation deliberately follows the **actual backend contract** in the supplied repository, rather than incompatible field names and routes in the initial brief.

## Testing status

- Java 21 compilation of nine dependency-free top-level classes: PASS.
- Direct live filesystem smoke test: PASS (recursive create/modify/delete, new directory, explicit snapshot reconciliation, sample limits, no deleted samples, submission order, queue backpressure).
- `node --check` on dashboard JavaScript: PASS.
- Maven is not installed in the generation environment and Maven Central DNS resolution is unavailable. Full Maven compilation, JUnit protocol tests, server integration, browser rendering and TLS handshake tests are NOT run. Run the commands above on a normal network-connected development PC before merging.

## Known limitations

- WatchService is not an audit log. Duplicate/coalesced events and missed short-lived changes are possible; rescans restore only the observable current state. No guaranteed rename or process attribution. The snapshot grows with directory size; use small lab folders.
- Queue and unacknowledged batches are in RAM; crash/restart or Ctrl+C can lose observations. Backpressure may lead to native overflow. Permanent protocol rejection stops the agent with an error. There is no disk spool, guaranteed disconnect notification, or periodic heartbeat yet. Dashboard shows the stored connection state, not live sockets.
- Samples are disabled by default; when enabled the limit is at most 16 KiB per event. Samples reflect file state at processing time, not necessarily observation time. Small synthetic files can fit entirely in that bound. Never enable sampling on personal files; path checks are not a sandbox against adversarial concurrent filesystem changes.
- The backend TCP and REST services are loopback-only/unauthenticated. Client-side TLS supports JVM truststore/keystore, certificate hostname checking and mutual TLS when a compatible listener requires a client certificate. No secure LAN listener or server-side authentication exists in the supplied backend; LAN mode is not accepted as complete.
- No local ransomware classification or destructive remediation. Existing backend results/alerts are shown as stored; actual GPU telemetry is unavailable. File activity chart is dependency-free HTML/CSS, not Chart.js, to keep the dashboard offline and avoid CDN dependencies.
