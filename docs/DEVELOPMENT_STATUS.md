# Development Status

Last updated: 2026-11-29

## Completed

- Preserved the existing Java 21 Maven project, master entry point, legacy endpoint hello, TCP port 5050, and version 1 EVENT_BATCH contract.
- Hardened TCP framing and handling with loopback binding, bounded client work, message limits, UTF-8 validation, socket timeouts, persistence-aware acknowledgements, and graceful lifecycle shutdown.
- Added Jackson event validation and normalized legacy and batch messages into the same persistence path.
- Added transactional SQLite endpoint, batch, event, alert, worker, task, attempt, and analysis-result repositories. Exact batch retries are idempotent.
- Added schema version 1 as an additive migration using PRAGMA user_version; the migration test verifies existing event rows remain.
- Connected accepted file-activity batches to one durable analysis task in the same transaction as event persistence. Legacy hello and endpoint-only lifecycle batches do not create analysis tasks.
- Added worker registration, persistent heartbeat state, stale-worker monitoring, task leasing, retry history, result validation, and idempotent result collection.
- Added a REST API on loopback port 8080 with health, endpoints, events, alerts, workers, tasks, and statistics routes. Existing TCP message formats are unchanged.
- Added a clearly labelled synthetic worker and a DetectionEngine seam. Bounded process and OpenMPI launcher adapters are integration boundaries, not proof of a native detector or MPI engine.
- Added isolated database tests for event reliability, migration, worker/task lifecycle, REST routes, process adapters, TCP, and benchmark execution.
- Updated API, architecture, schema, setup, worker, distributed task, OpenMPI, testing, benchmark, and CUDA handover documentation.
- Added the native C++17 analysis module, CPU reference, optional CUDA kernel, versioned C ABI, explainable risk scorer, synthetic CLI, CMake configuration, and MPI handoff notes. Native CUDA has not been compiled in this environment.

## Verification

- mvn clean verify with Maven 3.10.1 and JDK 21: passed.
- JUnit: 30 tests run, 0 failures, 0 errors, 0 skipped.
- Spring Boot executable JAR repackage: passed.
- git diff --check: passed (working-tree line-ending warnings only).
- Native CPU shared library and CLI compiled with MinGW g++ in C++17 mode. The CLI was not run; CUDA and CMake were unavailable.
- Synthetic backend benchmark: see performance-benchmarks.md for raw trials and limits.

## Current implementation limits

- The CPU native detector has been compiled, but the CUDA kernel source has not been compiled or run; no JNI bridge is included.
- No OpenMPI executable or native MPI worker has been compiled or run.
- Java process adapters define bounded JSON process seams. The native C ABI contract is in docs/NATIVE_ENGINE_HANDOFF.md; Person 3 should confirm it against the MPI worker before integration.
- nvcc, mpiexec, mpirun, mpicc, and cmake were not found in the inspected execution environment.
- The HTTP worker API is loopback-bound by default and has no authentication. Do not expose it to a network without a separate security design.
- This prototype does not infer alerts from SUSPICIOUS_ACTIVITY; alerts are returned only when explicitly persisted by an agreed detector.

## Current defaults

- TCP: loopback port 5050, 10 client workers, 40 queued clients, 30 second socket read timeout, 1 MiB maximum frame, up to 500 events per batch.
- REST: loopback port 8080, routes under /api/v1, list default 50 and maximum 1,000 rows.
- Worker heartbeat expiry: 30 seconds, sweep every 5 seconds.
- Task retry limit: 3 attempts.
- Database: data/ransomguard.db relative to the working directory; configurable by RANSOMGUARD_DB_PATH.

## Next step

Person 3 should review and confirm the native C ABI, then build the CPU library and CUDA backend with the target CMake, Toolkit, and compiler versions before claiming GPU execution.
