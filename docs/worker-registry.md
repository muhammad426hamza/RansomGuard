# Worker Registry and Heartbeats

## Registration

Workers register with `POST /api/v1/workers`:

```json
{
  "name": "cpu-worker-01",
  "capabilities": ["cpu", "synthetic-demo"]
}
```

The master assigns an opaque `worker-<UUID>` ID and stores the name, capability list, registration time, status, and last heartbeat in SQLite. Names must be 1–80 printable characters. There may be at most 32 unique capabilities, each no longer than 64 characters.

New workers start ONLINE. Supported persisted statuses are `ONLINE`, `BUSY`, `OFFLINE`, and `ERROR`. Workers may heartbeat as ONLINE, BUSY, or ERROR. OFFLINE is assigned by an explicit graceful shutdown or by the master after heartbeat expiry.

## Heartbeat behavior

Workers periodically call `POST /api/v1/workers/{workerId}/heartbeat`:

```json
{"status":"ONLINE"}
```

The master updates `last_heartbeat_utc` for every heartbeat. An ONLINE heartbeat does not make a worker available while it owns an assigned task; it remains BUSY until its task completes or is released. A worker reporting ERROR has its active leases released in the same database transaction.

The defaults are a 30 second timeout and a 5 second sweep interval. Configure them with `RANSOMGUARD_WORKER_HEARTBEAT_TIMEOUT` (ISO duration, such as `45s`) and `RANSOMGUARD_WORKER_SWEEP_INTERVAL_MS`.

Each sweep only updates workers whose last heartbeat is older than the cutoff and whose status is not already OFFLINE. Expiring a worker and requeueing its in-progress tasks are one SQLite transaction. A later ONLINE heartbeat recovers an OFFLINE worker.

## REST routes

- `POST /api/v1/workers` — register; returns `201 Created`.
- `GET /api/v1/workers?limit=50&offset=0` — paginated list.
- `GET /api/v1/workers/{workerId}` — worker details.
- `GET /api/v1/workers/{workerId}/status` — current status and last heartbeat.
- `POST /api/v1/workers/{workerId}/heartbeat` — update heartbeat.
- `POST /api/v1/workers/{workerId}/tasks/claim` — claim at most one task.
- `POST /api/v1/workers/{workerId}/shutdown` — mark OFFLINE and release any active lease.

An unknown worker returns a sanitized `404 WORKER_NOT_FOUND` response. A worker that is BUSY, OFFLINE, or in ERROR state cannot claim another task.

## Simulation

Run the server, then start a local mock worker from `java-application`:

```powershell
mvn dependency:build-classpath "-Dmdep.outputFile=target/dependency-classpath.txt"
$dependencyClasspath = (Get-Content target/dependency-classpath.txt -Raw).Trim()
java -cp "target/classes;$dependencyClasspath" com.ransomguard.worker.SimulatedWorkerClient `
  http://127.0.0.1:8080 demo-worker 500
```

The worker uses a bounded heartbeat scheduler, polls for work, executes the explicitly synthetic mock engine, and reports a result labelled `SIMULATED`. It does not inspect or modify files and does not perform ransomware detection.
