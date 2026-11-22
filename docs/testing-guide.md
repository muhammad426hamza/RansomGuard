# Testing Guide

## Requirements and full verification

Use Java 21 and Maven. From `java-application` in PowerShell:

```powershell
mvn clean verify
```

The tests run against isolated temporary SQLite databases. They do not use the default `data/ransomguard.db` and do not perform filesystem activity beyond creating/removing their temporary database directories.

If a terminal defaults to a different JDK but Java 21 is installed, set `JAVA_HOME` for the Maven process only:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
mvn clean verify
```

## Test coverage

- Event validation: legacy compatibility, schema versioning, malformed JSON, duplicate keys, event limits.
- SQLite: prepared writes, transaction rollback, exact batch retry idempotency, concurrent batch submissions, safe schema upgrade, and event/task atomicity.
- TCP: legacy and batch acknowledgements, persistence failures, framing limits, socket timeout, and shutdown.
- Worker registry: unique registration, capabilities, status transitions, heartbeat expiry, recovery, and avoiding repeated writes for already-offline workers.
- Task lifecycle: concurrent task claims, attempts, worker failure, timeout/requeue, retry exhaustion, completion timestamps, result validation, and idempotent duplicate results.
- REST: health, existing event/endpoint/alert routes, worker registration/status/heartbeat, task routes, statistics, pagination, and sanitized errors.
- Process boundary: JSON stdin/stdout, stderr capture, non-zero exits, output bounds, timeouts, native result validation, and clearly labelled mock results.
- Worker simulation: the mock worker registers, claims an event-derived task, submits a synthetic result, and shuts down through HTTP.
- Benchmark harness: a database-backed synthetic worker workload completes with actual timings.

## Manual local demonstration

Start the server from `java-application`:

```powershell
java -jar target/ransomguard-server-1.0.0.jar
```

In another PowerShell terminal, send a synthetic batch and run a mock worker:

```powershell
mvn dependency:build-classpath "-Dmdep.outputFile=target/dependency-classpath.txt"
$dependencyClasspath = (Get-Content target/dependency-classpath.txt -Raw).Trim()
java -cp "target/classes;$dependencyClasspath" com.ransomguard.client.EndpointClient --batch
java -cp "target/classes;$dependencyClasspath" com.ransomguard.worker.SimulatedWorkerClient `
  http://127.0.0.1:8080 demo-worker 500 --once
```

The mock result contains `analysisMode: SIMULATED`, `synthetic: true`, and `detectionPerformed: false`. It is not an alert or a detection result.

## MPI and CUDA tests

The Java JSON process adapter is tested with a local fixture process. That does not prove that CUDA or OpenMPI is installed, compiled, or working. Test an actual native executable only after the toolchain and the other team's input/output contract are available.
