# Backend Setup Guide

## Requirements

- JDK 21 (the Maven compiler target is Java 21)
- Apache Maven 3.10.1 or compatible
- Windows PowerShell for the examples below

The Java TCP, REST, worker registry, task queue, mock worker, and Java benchmark do not require CUDA, OpenMPI, a native compiler, or an external database server.

## Build and test

From the repository's java-application directory:

    mvn clean verify

Tests use isolated SQLite databases. The build creates target/, which is ignored by Git.

If your terminal defaults to a different JDK, set Java 21 for the Maven process only:

    $env:JAVA_HOME = 'C:Program FilesJavajdk-21'
    mvn clean verify

## Run the master server

    java -jar target/ransomguard-server-1.0.0.jar

The existing com.ransomguard.server.MasterServer main class remains the configured entry point. Spring Boot starts HTTP on 127.0.0.1:8080; the managed TCP lifecycle starts the accept loop on a separate thread at 127.0.0.1:5050. The default database is data/ransomguard.db relative to the process working directory. Ctrl+C stops both listeners gracefully.

Configure with RANSOMGUARD_HTTP_ADDRESS, RANSOMGUARD_HTTP_PORT, RANSOMGUARD_TCP_PORT, RANSOMGUARD_DB_PATH, RANSOMGUARD_WORKER_HEARTBEAT_TIMEOUT, RANSOMGUARD_WORKER_SWEEP_INTERVAL_MS, and RANSOMGUARD_TASK_MAX_ATTEMPTS. The defaults are loopback listeners, a 30 second worker timeout, a 5 second sweep interval, and 3 task attempts. The API has no authentication.

## Demonstrate endpoint ingestion and a synthetic worker

In a second PowerShell terminal from java-application, get the dependency classpath and send a harmless sample batch:

    mvn dependency:build-classpath "-Dmdep.outputFile=target/dependency-classpath.txt"
    $dependencyClasspath = (Get-Content target/dependency-classpath.txt -Raw).Trim()
    java -cp "target/classes;$dependencyClasspath" com.ransomguard.client.EndpointClient --batch

Run a local synthetic worker against the master's REST API:

    java -cp "target/classes;$dependencyClasspath" com.ransomguard.worker.SimulatedWorkerClient http://127.0.0.1:8080 demo-worker 500 --once

The worker registers, heartbeats, claims eligible work, and submits a result labelled SIMULATED, synthetic: true, detectionPerformed: false. It does not inspect or modify files and does not create an alert.

## REST API

Try the routes listed in API_SPECIFICATION.md. For example:

    Invoke-RestMethod http://127.0.0.1:8080/api/v1/health
    Invoke-RestMethod 'http://127.0.0.1:8080/api/v1/tasks?status=PENDING&limit=50&offset=0'
    Invoke-RestMethod http://127.0.0.1:8080/api/v1/statistics

List routes accept limit (default 50, valid 1..1000) and non-negative offset. Worker and task routes are also documented in the API specification.

## Benchmark

The benchmark uses temporary databases, synthetic JSON input, and deterministic CPU hashing. It does not create files, perform ransomware detection, or use MPI/CUDA. Example:

    java -cp "target/classes;$dependencyClasspath" com.ransomguard.benchmark.BackendBenchmark --tasks=100 --workers=4 --iterations=100000 --trials=3

The output includes per-trial timing, throughput, average persisted processing duration, mean speedup, and parallel efficiency. Record new results with their machine and JDK details; do not generalize one local run to MPI/GPU performance. See performance-benchmarks.md.

## Database location and test isolation

Start from java-application to use java-application/data/ransomguard.db. The system property ransomguard.db.path or RANSOMGUARD_DB_PATH can override it. API integration tests use unique temporary SQLite databases, not this default database.
