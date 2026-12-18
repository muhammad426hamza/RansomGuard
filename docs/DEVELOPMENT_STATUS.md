# Development Status

Last updated: 2026-12-08

## Reset Analysis session support (2026-12-08)

- Added an authenticated, CSRF-protected `POST /api/v1/analysis/reset` operation and dashboard control. Reset is disabled unless an administrator password is configured; the dashboard signs in through the admin session API, obtains a CSRF token, and requires confirmation before requesting the reset.
- SQLite schema version 2 introduces durable analysis sessions and assigns existing evidence to the initial session. Reset atomically closes the current session and opens a new one without deleting historical events, batches, alerts, tasks, or results. Endpoint and worker registrations remain outside session scope.
- Event ingestion, task creation/claim/result handling, result listings, and dashboard analysis statistics use the active session. A reset returns HTTP 409 while a task is pending, assigned, or running. Closed-session tasks cannot accept later worker results.
- Dashboard reset feedback includes a loading state, success/error notifications, and a refresh after success. The confirmation explains that prior evidence is retained.
- Verification: `mvn -f java-application/pom.xml verify` passed with 42 tests, 0 failures, 0 errors, and 2 optional native-adapter tests skipped; endpoint `mvn -f endpoint-agent/pom.xml verify` passed with 5 tests. Reset-focused API/database tests passed (7 tests), API regression tests passed (5 tests), JavaScript syntax check and `git diff --check` passed. The packaged dashboard was rebuilt after cache-busting its updated assets.
- Harmless Windows end-to-end demonstration used the actual endpoint agent and two-rank MS-MPI/CUDA worker with one CUDA rank, a loopback server, and a dedicated database/temporary monitoring directory. After reset, the same connected endpoint and worker processed new benign activity: the new session contained 7 events, 3 completed tasks, and 3 results; inspected results reported `MPI_CUDA` with one active GPU rank. Read-only SQLite inspection confirmed the prior session still contained 8 events, 4 tasks, and 4 results. No alerts were fabricated and detection thresholds were unchanged.
- Limits: this verifies one Windows host, not cross-machine or multi-node operation. Risk scoring remains experimental and uncalibrated. Reset must be configured with `RANSOMGUARD_ADMIN_PASSWORD`; without it the reset endpoint is disabled.

## Completed

- Preserved the existing Java 21 Maven project, master entry point, legacy endpoint hello, TCP port 5050, and version 1 EVENT_BATCH contract.
- Hardened TCP framing and handling with loopback binding, bounded client work, message limits, UTF-8 validation, socket timeouts, persistence-aware acknowledgements, and graceful lifecycle shutdown.
- Added Jackson event validation and normalized legacy and batch messages into the same persistence path.
- Added transactional SQLite endpoint, batch, event, alert, worker, task, attempt, and analysis-result repositories. Exact batch retries are idempotent.
- Added schema version 1 as an additive migration using PRAGMA user_version; the migration test verifies existing event rows remain.
- Connected accepted file-activity batches to one durable analysis task in the same transaction as event persistence. Legacy hello and endpoint-only lifecycle batches do not create analysis tasks.
- Added worker registration, persistent heartbeat state, stale-worker monitoring, task leasing, retry history, result validation, and idempotent result collection.
- Added a REST API on loopback port 8080 with health, endpoints, events, alerts, workers, tasks, and statistics routes. Existing TCP message formats are unchanged.
- Added a clearly labelled synthetic worker and a DetectionEngine seam. `PROCESS` invokes the native JSON worker; `OPENMPI` invokes the repository-managed MPI worker; `OPENMPI_SIMULATED` remains synthetic-only.
- Added isolated database tests for event reliability, migration, worker/task lifecycle, REST routes, process adapters, TCP, and benchmark execution.
- Updated API, architecture, schema, setup, worker, distributed task, OpenMPI, testing, benchmark, and CUDA handover documentation.
- Added the native C++17 analysis module, CPU reference, CUDA kernel, versioned C ABI, explainable risk scorer, synthetic CLI, CMake configuration, and MPI handoff notes. The native CUDA target is now compiled with Windows CUDA Toolkit 13.5 for the RTX A2000 (compute capability 8.6).
- Added an optional JSON-line native worker around the C ABI. It validates bounded version 1 analysis requests, decodes only endpoint-provided samples, computes entropy and behavioral risk features, and returns the selected execution backend. This worker is experimental and does not create alerts.
- Added the repository-managed `native/mpi` source and opt-in `RG_ENABLE_MPI` CMake targets. The real worker partitions task events and sample bytes across ranks, calls the existing CPU C ABI on disjoint work, gathers features, reduces activity metrics, and invokes the shared risk scorer once on rank 0. The previous synthetic MPI worker is retained separately.
- Added Java launcher-prefix arguments for OpenMPI so Windows can invoke a WSL distribution without shell parsing. The actual Java-to-WSL-to-MPI result path passed.
- Added repeatable MPI tests for rank counts, uneven/empty work, bounds, CPU parity, result size, failure, and the preserved synthetic contract; added a native CPU/MPI benchmark and Windows environment/build scripts.
- Added configurable JSON argument vectors to the Java process adapter so executable paths with spaces and WSL launcher arguments are passed without shell splitting.
- Added a Windows Microsoft MPI adapter and `MSMPI`/`MSMPI_CUDA` modes. Hybrid mode requires CUDA on selected ranks (one by default), labels the result `MPI_CUDA` only after actual device execution, and leaves remaining ranks on CPU.
- Added a dashboard panel for completed results, including returned risk signals and explicit synthetic MPI labelling.
- Added `GET /api/v1/analysis-results`, a paginated result-only view so the dashboard does not fetch task input JSON or sampled file bytes.

## Verification

- `mvn -f java-application/pom.xml verify` with Maven 3.10.1 and Temurin JDK 21.0.13.1: passed; 36 tests, 0 failures, 0 errors, 2 optional native-adapter tests skipped when integration settings were absent. The WindowsHybrid script separately ran the configured Java-to-MS-MPI/CUDA adapter test. `mvn -f endpoint-agent/pom.xml verify`: 5 tests, 0 failures, 0 errors, 0 skipped, including shutdown-drain and timeout tests.
- Spring Boot executable JAR repackage: passed.
- Dashboard JavaScript syntax check with `node --check`: passed.
- Native CPU-only CMake build with CMake 3.28.3/g++ 13.3: `rg_cuda`, `rg_cli`, `rg_json_worker`, `rg_mpi_json_worker`, and `rg_mpi_synthetic_worker` built successfully in Ubuntu 24.04 WSL/OpenMPI 4.1.6.
- `bash native/mpi/tests/run_mpi_tests.sh`: 9 tests discovered, 8 passed and the opt-in CUDA/MPI test skipped in WSL. The WindowsHybrid build script runs all 9 with CUDA enabled; 1/2/4 ranks, CPU parity, bounded input, failure cases, synthetic-mode separation, and the required one-GPU-rank hybrid case passed.
- Windows Visual Studio 2026/CMake 4.3.1 CUDA 13.5 + MS-MPI Release build: passed. CTest: 1/1 CUDA API/device/parity test passed. The Windows JSON worker returned `backend=CUDA` with `--require-cuda`; parity tests include empty, low/high entropy, unequal-size, and repeated safe samples.
- Windows MS-MPI hybrid integration: two ranks with one required CUDA rank returned `backend=MPI_CUDA`, reported one active GPU rank, and matched CPU features, activity, and risk. WSL/OpenMPI CPU regression: 9 tests, 8 passed and the opt-in CUDA/MPI test skipped because CUDA Toolkit remains absent from WSL.
- `scripts/validate-environment.ps1 -RequireOpenMpi -RequireWindowsCuda -RequireWindowsMpi`: passed without system changes. `scripts/build-project.ps1 -NativeBuild WindowsHybrid`: completed both Maven builds, Windows CUDA/MS-MPI build and CTest, and the native parity suite; it also runs the Java-to-MS-MPI/CUDA test with explicit settings.
- Java TCP-to-SQLite-to-worker-to-native CPU process path: passed with a safe temporary monitoring directory and isolated database. The stored result was NATIVE, synthetic=false, detectionPerformed=true, and returned an experimental low risk signal; no alert was fabricated.
- Live endpoint-to-MasterServer-to-SQLite-to-Java-worker-to-two-rank native MPI flow: passed on temporary loopback ports 18080/15050. The completed task contained two endpoint samples and returned `NATIVE`, `synthetic=false`, engine `ransomguard-mpi-c-api-v1`, and backend `MPI_CPU`. The results API returned the result without `sampleBase64`, `payloadJson`, or task-input fields; the dashboard page returned HTTP 200.
- Fresh final safe Windows endpoint flow: one endpoint and 4 events persisted in a unique SQLite database; the Java worker completed 2 tasks and stored 2 results through MS-MPI/CUDA. Both dashboard rows reported `MPI_CUDA`; the inspected result confirmed two ranks and one active CUDA rank. Result and read-only task APIs omitted sample-bearing fields, and event metadata did not contain `sampleBase64`. Alerts remained empty; dashboard displayed the real results with HTTP 200. The endpoint agent's 10-second bounded shutdown drain completed without a warning after ACKs; Spring Boot logged graceful shutdown and ports 18080/15050 were confirmed closed.
- Native MPI outputs for 1/2/4 ranks matched CPU activity, feature rows, and score; rank work counts confirmed partitioned work. Invalid requests fail nonzero, and Java process failure/timeout handling passed.
- Native CPU/CUDA and Windows MPI/CUDA benchmark runs use deterministic in-memory samples, validate output parity, and retain raw trials in `docs/benchmark-results/`. CUDA kernel timing is reported separately from API and process time. The 64 MiB CUDA API median beat single-thread CPU but lost to adaptive and four-thread CPU; all tested MPI_CUDA process profiles were slower than CPU serial. No general GPU speedup is claimed. See `native-analysis-benchmarks.md`.
- `node --check java-application/src/main/resources/static/dashboard/app.js`: passed.
- `git diff --check`: passed (working-tree line-ending warnings only).
- Synthetic backend benchmark: see performance-benchmarks.md for raw trials and limits.

## Current implementation limits

- OpenMPI remains a CPU-only Ubuntu 24.04 WSL path; CUDA Toolkit installation and execution were on the Windows host only. Microsoft MPI and CUDA hybrid verification has been run on this single Windows machine. A second machine or multi-node cluster has not reproduced the build yet.
- The native result is an experimental batch-level risk signal using starter thresholds, not a ransomware verdict. No automatic alert policy is configured. Returned per-sample detail is capped at 128 rows to stay below Java's 64 KiB stored-result limit; all samples still contribute to feature aggregation and scoring.
- No real ransomware classification is established. Native risk thresholds are starter classroom assumptions and need calibration on labeled benign/safe data. No automatic risk-to-alert policy is configured; alerts remain only those explicitly persisted by an agreed detector.
- The HTTP worker API is loopback-bound by default and has no authentication. Do not expose it to a network without a separate security design.
- The endpoint agent's event queue is in memory and shutdown drain is bounded to 10 seconds. If the master is unavailable or the queue cannot drain before the deadline, queued unacknowledged events may be lost; crash-safe queue recovery is not implemented.
- This prototype does not infer alerts from SUSPICIOUS_ACTIVITY; alerts are returned only when explicitly persisted by an agreed detector.

## Current defaults

- TCP: loopback port 5050, 10 client workers, 40 queued clients, 30 second socket read timeout, 1 MiB maximum frame, up to 500 events per batch.
- REST: loopback port 8080, routes under /api/v1, list default 50 and maximum 1,000 rows.
- Worker heartbeat expiry: 30 seconds, sweep every 5 seconds.
- Task retry limit: 3 attempts.
- Database: data/ransomguard.db relative to the working directory; configurable by RANSOMGUARD_DB_PATH.

## Next step

Run [TEAMMATE_SETUP.md](TEAMMATE_SETUP.md) on another team member's machine and coordinate the benign risk calibration review with Person 2. Keep the WSL OpenMPI path CPU-only. Do not commit or push without approval.
