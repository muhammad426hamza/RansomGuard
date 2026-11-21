# Distributed Processing Design

## Status

OpenMPI is not implemented or claimed operational. The current integration point is the Java `EventProcessor` and its `EventHandler`. The current `PersistentEventHandler` validates and stores events locally; it does not distribute work.

## Planned master/worker flow

1. The Java master persists an accepted event batch.
2. It converts analysis-ready events into a documented native work record that includes a stable work ID, endpoint/batch identity, event features, and schema version.
3. An OpenMPI master distributes independent batch ranges to CPU workers. `Scatterv`/`Gatherv` should be used only after workload shape and result sizes justify them.
4. Workers return per-batch feature or score records. The master validates worker IDs, work IDs, and result counts before aggregation.
5. Aggregated results can be stored as alerts only after the agreed risk model produces a result. Entropy alone is not proof of ransomware.

## Java/native boundary

Keep the wire protocol and persistence layer independent from MPI. The first native boundary should be a versioned C-compatible interface or a separately launched native service; select JNI versus service transport after confirming Windows toolchain and OpenMPI availability. Document ownership, buffer lengths, error codes, and shutdown behavior before implementation.

## Evaluation

The future evaluation should compare single-thread CPU, multithread CPU, MPI CPU, CUDA GPU, and MPI plus CUDA using the same reproducible benign dataset. Record batch size, worker count, device, warm-up policy, elapsed time, throughput, speedup, and parallel efficiency. Do not publish values until measured on the target setup.
