# RansomGuard Viva Guide

## 60-second project summary

RansomGuard is a defensive academic prototype that connects endpoint file-activity events to a Java master. The master validates event batches, stores accepted data in SQLite, and creates durable analysis tasks. A worker can process a task with CPU code, CUDA, or MPI. The Windows demonstration uses two Microsoft MPI ranks, assigns one rank to required CUDA work, and returns a native result to the REST API and dashboard. The system reports experimental behavioral risk signals; it does not claim to prove ransomware or create alerts automatically.

## Architecture to explain

1. The endpoint agent watches only its configured directory and sends the existing version 1 event batch over loopback TCP port 5050. Frames and sample sizes are bounded.
2. Java validates the batch and commits endpoint, event, batch, and eligible task records transactionally to SQLite. A repeated batch does not duplicate its events or task.
3. A worker registers through the REST API on loopback port 8080 and claims a durable task. Task claims, retries, attempts, and results are persisted.
4. The configured Java process adapter starts a native worker with one JSON request. It passes argument tokens directly, enforces time/output limits, and does not expose native pointers to Java.
5. The native worker computes byte histograms and entropy from bounded samples included in the task. MPI distributes event/sample work and gathers compact feature rows; rank 0 aggregates the window and scores it once.
6. The results API returns the stored result without returning task inputs or Base64 sample data. Alerts remain empty unless an agreed detector explicitly persists one.

The event, task metadata, and result listing routes also redact known sample-bearing fields. Only the worker task-claim path returns task input JSON because the assigned worker needs those bounded bytes. The HTTP API is loopback-only and unauthenticated in this academic prototype.

## Explain the parallel and distributed parts

- Multithreaded CPU processing splits sample work among CPU threads in one process.
- CUDA processes a batch on the NVIDIA GPU. The kernel computes byte histograms; the full API call also includes host/device transfers and synchronization.
- MPI starts multiple processes called ranks. Rank 0 validates and partitions the request; MPI collectives distribute work and aggregate results. This is distributed processing even when all ranks run on one computer.
- `MPI_Scatterv` sends uneven event descriptors and sample-byte partitions. `MPI_Reduce` combines activity counters; `MPI_Gatherv` returns compact feature rows; rank 0 sorts them and applies the shared scorer once.
- The Windows hybrid mode uses Microsoft MPI. Its configured GPU rank calls the CUDA-required API; other ranks use the CPU reference. The worker fails if a requested CUDA rank cannot confirm GPU execution.
- OpenMPI remains a separate CPU-only WSL path. The project does not install the CUDA Toolkit in WSL.

## Performance results to state accurately

The Windows measurements use deterministic, in-memory samples and validate output parity. In the 64 MiB native API workload, CUDA took a median 31.826 ms with 1.184 ms kernel time. This beat the single-thread CPU median of 37.468 ms but was slower than adaptive CPU at 5.765 ms and four CPU threads at 11.000 ms. For the four process-level profiles, two-rank MPI_CUDA took 157.55–212.72 ms, while CPU serial took 11.44–77.56 ms. Process startup, MPI, and CUDA setup dominate these bounded workloads, so the prototype does not demonstrate an end-to-end GPU or MPI speedup.

Refer to [native-analysis-benchmarks.md](native-analysis-benchmarks.md) for methods and [benchmark-results/](benchmark-results/) for raw trials. Do not present kernel-only time as full-pipeline speedup.

Use these definitions when discussing the measurements:

- `speedup = sequential CPU time / comparison time` for the same input and measured boundary.
- `parallel efficiency = speedup / worker count` for a CPU process/thread count. Do not use the CUDA hardware concurrency field as if it were a CPU core count.
- For the native MPI benchmark, speedup and efficiency use the one-rank MPI process time as their MPI baseline; the reported process time includes launcher startup and shutdown. This is separate from speedup against the sequential CPU baseline.
- For the native MPI benchmark, speedup and efficiency use the one-rank MPI process time as their MPI baseline; the reported process time includes launcher startup and shutdown. This is separate from speedup against the sequential CPU baseline.
- CUDA kernel time excludes parts of the API path such as host/device transfers and setup. MPI process timing includes launcher startup, rank coordination, communication, aggregation, and shutdown; the report identifies timing fields separately.
- The measured Microsoft MPI runs used multiple ranks on one Windows host. They demonstrate MPI communication and work partitioning, not multi-node execution.

## Security and model limits

- The demonstration writes only ordinary text inside a new ignored endpoint-agent/target directory.
- The native worker consumes supplied sample bytes; it does not open endpoint file paths or modify files.
- Entropy is one feature, not proof of malicious activity. Scores use starter thresholds that are not calibrated against a labeled dataset.
- Risk results are informational. There is no automatic score-to-alert policy.
- HTTP and TCP bind to loopback by default and do not provide authentication. Do not expose them to a network without a separate design.

## Persistence and worker recovery

- SQLite is initialized and migrated by `DatabaseManager`. Event, batch, and eligible analysis-task writes are committed together so an accepted batch cannot leave a task without its source events.
- Workers register and send heartbeats. A task is assigned with a lease and attempt-history row. A worker error or a stale heartbeat releases eligible work for retry until the configured attempt limit; exhausted work becomes failed.
- The Java process adapter bounds the JSON request and captured output, limits concurrent processes, enforces a timeout, and attempts to stop the process tree. A native or launcher failure is returned to the task service so it can record the failed attempt.
- These checks demonstrate bounded retry behavior in a single-process prototype. They do not provide replicated storage or multi-host high availability.

## Native interface

Java invokes the native JSON-line process boundary using command argument tokens, not shell concatenation. The process worker validates the request, decodes only Base64 samples supplied in that task, calls the versioned C ABI, and emits one result line. The C ABI keeps allocation ownership with the caller and returns status codes and feature structures. The MPI worker uses the same C ABI on each rank and invokes the shared risk scorer on rank 0.

## Submission checklist

- [ ] Confirm Java 21/Maven build and endpoint-agent build on the presentation computer.
- [ ] Select the actual CUDA/MS-MPI run or the explicitly labelled CPU-only fallback.
- [ ] Verify the chosen native worker mode from result metadata; do not describe CPU or synthetic execution as GPU detection.
- [ ] Save terminal evidence for tests, CUDA-required execution, MPI rank/backend output, and the dashboard result.
- [ ] Preserve the raw benchmark files and explain timing boundaries and observed slowdowns.
- [ ] Review the final architecture, API, event, database, CUDA, distributed-design, setup, and demo documentation.
- [ ] Include the risk-calibration results and Person 2's review status; do not claim accuracy without labeled data.
- [ ] Check Git status and stage only RansomGuard implementation, tests, scripts, documentation, and benchmark artifacts approved for submission.
- [ ] Keep unrelated assignment files out of RansomGuard commits while preserving them in the workspace.
- [ ] Add any institution-specific cover sheet, format, or submission item only when the course instructions require it; this guide does not invent those requirements.

## Useful demonstration evidence

Follow [FINAL_DEMONSTRATION.md](FINAL_DEMONSTRATION.md). The latest safe Windows run persisted one endpoint, four events, two completed tasks, and two results. The dashboard showed both as `MPI_CUDA`; the inspected result reported two ranks and one active CUDA rank. The results and read-only task APIs omitted sample-bearing fields, and event metadata contained no `sampleBase64`. Alerts remained empty and the dashboard returned HTTP 200. Both service ports were closed after shutdown. The endpoint agent allows up to 10 seconds for an event queue drain and warns if that deadline expires.

## Likely questions

### Why can CUDA be slower than CPU?

For small workloads, kernel launch, transfers, and setup cost more than the byte analysis. Larger batches amortize some setup, but the adaptive multithreaded CPU path is still faster in this prototype.

### Why use one GPU rank?

The test host has one RTX A2000. Giving multiple MPI ranks concurrent ownership of one GPU can add contention and duplicate context/memory costs. One GPU rank keeps that resource assignment bounded and testable.

### Does a high score mean the endpoint is infected?

No. The score is based on uncalibrated classroom thresholds and limited behavioral features. It is an experimental signal, not a diagnosis or alert.

### How is the system defensive and safe to test?

The project monitors only a configured safe directory in the demonstration, uses benign text and generated in-memory buffers, and does not implement encryption, file destruction, or ransomware behavior.
