# Backend Benchmark Results

## Scope

This benchmark measures the Java SQLite-backed event/task path plus synthetic CPU hashing with one or four Java worker threads. It uses generated JSON batches and temporary SQLite databases. It does not touch user files, perform detection, or execute CUDA/OpenMPI code.

## Recorded run

Command:

    java -cp "target/classes;$dependencyClasspath" com.ransomguard.benchmark.BackendBenchmark --tasks=100 --workers=4 --iterations=100000 --trials=3

The harness performs warm-up work before three measured trials. Results from the inspected Windows 11 environment (JDK 21, Intel Xeon W-11955M CPU @ 2.60GHz, 2026-11-21):

| Trial | Workers | Elapsed (s) | Throughput (tasks/s) |
| --- | ---: | ---: | ---: |
| 1 | 1 | 1.7795 | 56.20 |
| 1 | 4 | 1.0748 | 93.04 |
| 2 | 1 | 1.6459 | 60.76 |
| 2 | 4 | 1.0037 | 99.64 |
| 3 | 1 | 1.6395 | 61.00 |
| 3 | 4 | 1.0013 | 99.87 |

Mean one-worker elapsed time was 1.6883 s; mean four-worker elapsed time was 1.0266 s. The harness reported mean speedup 1.6446x and parallel efficiency 0.4111 (41.11%) for four workers. Per-task synthetic CPU work was 100,000 SHA-256 iterations.

## Interpretation limits

This is a local Java executor and SQLite task-queue measurement. It is not a CPU-versus-GPU comparison, an OpenMPI result, or evidence that a native detection engine is operational. Results depend on the machine, filesystem, JDK, database state, and scheduler. Re-run on the target machine and retain the JSON output before using the numbers in a report.
