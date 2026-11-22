# Distributed Processing Design

## Current status

The Java master has a durable worker and task protocol. Workers register, heartbeat, claim queued analysis tasks, and return validated results through REST. Task assignment and attempt history are stored in SQLite. The included SimulatedWorkerClient demonstrates this protocol with synthetic output.

The OpenMPI and CUDA native engines are not implemented or claimed operational. The Java process adapter is an integration seam for a future native executable; it does not itself distribute work using MPI or run GPU kernels.

## Current master/worker flow

1. The TCP master validates an accepted legacy hello or version 1 EVENT_BATCH.
2. It commits the endpoint, batch, events, and (for file-activity batches) one analysis task in a single SQLite transaction.
3. The worker registry stores worker identity, capabilities, status, and heartbeat.
4. An available worker claims the oldest pending task. The master assigns a lease and records an attempt.
5. A worker returns either a validated result or a failure. The task result and completion state are persisted transactionally; failure or worker expiry requeues the task while attempts remain.
6. REST exposes current workers, tasks, attempts, results, and aggregate persisted counts.

The current task message uses a versioned ANALYSIS_REQUEST JSON document. See distributed-task-management.md for the stored request and result shapes.

## Future OpenMPI master/worker

A native MPI worker must be agreed and compiled separately. Rank 0 should validate a bounded request, split independent work among ranks, collect each rank's output, and return one versioned result record. Scatterv and Gatherv are options only if the agreed payload layout and measured workload justify them. Validate task ID, source batch, rank result counts, output sizes, and exit status before collection.

The current OpenMpiProcessAdapter launches a configured external command using argument tokens without a shell. It applies concurrency, input/output, and time bounds, then validates the returned JSON envelope. This is only a process boundary; availability of a launcher or native worker must be verified separately.

## Java/native contract

Keep TCP ingest and SQLite persistence independent of native code. Before implementation, coordinate the exact request fields, C ABI or process JSON schema, ownership, buffer lengths, return codes, failure semantics, and shutdown behavior with Person 2. Do not guess a CUDA signature or map arbitrary scores into alerts.

## Benchmarking

The implemented benchmark exercises Java task persistence and synthetic CPU work only. It is not an MPI/CUDA benchmark. Native evaluation should use the same safe synthetic input and compare single-thread CPU, Java multithread CPU, MPI CPU, CUDA GPU, and MPI plus CUDA only after those implementations exist. Record toolchain, hardware, batch sizes, warm-up, repeated timings, throughput, speedup, and parallel efficiency.
