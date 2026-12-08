# Distributed Processing Design

## Current status

The Java master has a durable worker and task protocol. Workers register, heartbeat, claim queued analysis tasks, and return validated results through REST. Task assignment and attempt history are stored in SQLite. `SimulatedWorkerClient` can use the default synthetic engine or a configured process engine.

The optional C++ JSON worker is integrated through the bounded `PROCESS` adapter and supports the existing C ABI's automatic CPU/CUDA path. The repository-managed `OPENMPI` worker distributes endpoint-provided samples across MPI CPU ranks. Windows `MSMPI` runs the same worker with Microsoft MPI CPU ranks; `MSMPI_CUDA` requires CUDA on its selected GPU ranks and returns `MPI_CUDA` only after actual CUDA execution. The earlier synthetic worker remains available under `OPENMPI_SIMULATED`. Windows CUDA, CPU parity, controlled hybrid rank execution, and the Java-to-MS-MPI/CUDA adapter have passed local verification; the end-to-end live endpoint-to-result flow is recorded separately in `INTEGRATION_PROGRESS.md`.

## Current master/worker flow

1. The TCP master validates an accepted legacy hello or version 1 EVENT_BATCH.
2. It commits the endpoint, batch, events, and (for file-activity batches) one analysis task in a single SQLite transaction.
3. The worker registry stores worker identity, capabilities, status, and heartbeat.
4. An available worker claims the oldest pending task. The master assigns a lease and records an attempt.
5. A worker returns either a validated result or a failure. The task result and completion state are persisted transactionally; failure or worker expiry requeues the task while attempts remain.
6. REST exposes current workers, tasks, attempts, results, and aggregate persisted counts.

The current task message uses a versioned ANALYSIS_REQUEST JSON document. See distributed-task-management.md for the stored request and result shapes.

## Native OpenMPI master/worker

Rank 0 validates the 1 MiB version 1 request and the 500-event/16 KiB sample bounds. It builds event descriptors and a contiguous buffer from the task's `sampleBase64` fields. `MPI_Scatterv` sends balanced contiguous event partitions and their actual sample bytes. Each rank calls `rg_compute_entropy_batch_cpu` with one local thread. Exact activity counts are combined with `MPI_Reduce`; compact feature rows are returned with `MPI_Gatherv`. Rank 0 orders the rows by original event index, derives aggregate entropy metrics, and calls `rg_score_activity_window` exactly once over the complete batch. The response includes each rank's event/sample/byte load and uses `analysisMode=NATIVE`, `synthetic=false`, and `execution.backend=MPI_CPU`.

The Java `OPENMPI` adapter launches the configured executable using argument tokens without a shell. `RANSOMGUARD_OPENMPI_LAUNCHER_ARGS_JSON` supports prefixes such as `wsl.exe -d Ubuntu-24.04 -- mpirun`. Windows modes use `RANSOMGUARD_MSMPI_LAUNCHER`, `RANSOMGUARD_MSMPI_EXECUTABLE`, `RANSOMGUARD_MSMPI_RANKS`, and `RANSOMGUARD_MSMPI_GPU_RANKS`; `MSMPI_CUDA` defaults to one required GPU rank. The bounded process adapter applies concurrency, 1 MiB input/output and process-time limits; the result collector validates and persists the returned envelope. CUDA-required ranks fail when device execution cannot be confirmed. The `OPENMPI_SIMULATED` adapter remains restricted to the `SIMULATED`/synthetic contract. Availability of a launcher, executable, and GPU must be verified separately on each machine.

## Java/native contract

Keep TCP ingest and SQLite persistence independent of native code. The `rg_json_worker` and `rg_mpi_json_worker` consume the versioned `ANALYSIS_REQUEST` task input and return the versioned native result contract. Their C ABI ownership and bounds are documented in NATIVE_ENGINE_HANDOFF.md and native/mpi/README.md. Both read only bytes in task input and never open event paths. Do not map arbitrary scores into alerts.

## Benchmarking

The Java benchmark covers task persistence and simulated CPU work. `native/cuda/tests/native_benchmark.cpp` measures identical in-memory bytes through CPU serial, CPU parallel, adaptive CPU, and required CUDA calls, including API and kernel time. `native/mpi/tests/benchmark_mpi.py` compares the same endpoint-style samples across CPU, MPI CPU, and controlled MPI+CUDA rank counts; its process time includes worker and launcher startup/shutdown. See the dated raw results in `docs/benchmark-results/` and interpretation in `docs/native-analysis-benchmarks.md`.
