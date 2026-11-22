# Backend Architecture

## Current system

RansomGuard is a defensive Java 21 prototype. The master accepts endpoint messages over its existing loopback TCP listener, validates and persists them in SQLite, and creates durable analysis work for event batches that contain file activity. Registered workers claim work over versioned REST routes and return validated results. The dashboard reads the same persisted state through REST.

```mermaid
flowchart LR
    EP[Endpoint or sample client] -->|NDJSON on 5050| TCP[TcpServer]
    TCP --> V[EventValidator and EventProcessor]
    V -->|single transaction| DB[(SQLite)]
    DB -->|pending task| Q[Durable task queue]
    W[Worker or simulator] -->|REST claim and heartbeat| WR[WorkerRegistry and TaskDispatcher]
    WR --> Q
    W -->|JSON result| RC[ResultCollector]
    RC --> DB
    UI[Dashboard or API client] -->|REST on 8080| API[Spring Boot API]
    API --> DB
    CLI[Configured native executable] -. JSON process boundary .-> W
```

## Components

- `TcpServer` retains the legacy endpoint hello and version 1 `EVENT_BATCH` protocols. It uses bounded client handling, socket timeouts, frame limits, persistence-aware acknowledgements, and loopback binding.
- `EventProcessor` validates messages before persistence. The transactional event handler stores endpoint, batch, events, and any analysis task derived from that batch in one SQLite transaction. Exact retries remain idempotent.
- `DatabaseManager` opens short-lived SQLite connections, enables foreign keys and a busy timeout, uses WAL mode, and upgrades the schema additively through `PRAGMA user_version`.
- `WorkerRegistry` stores worker identity, capabilities, status, and heartbeat timestamps in SQLite. A scheduled master-side sweep expires stale workers and releases their task leases transactionally.
- `AnalysisTaskRepository` is the durable queue and task history store. A claim atomically changes a worker from ONLINE to BUSY, assigns one PENDING task, increments the attempt count, and records an attempt row.
- `ResultCollector` validates the versioned result envelope and writes one final result per task. An identical retry is safe; a changed duplicate is rejected.
- `DetectionEngine` separates task processing from any specific implementation. The mock engine is explicitly synthetic. Process and OpenMPI adapters use bounded JSON input/output, process limits, and timeouts.
- `RestApiController`, `WorkerApiController`, `TaskApiController`, and `StatisticsApiController` reuse repositories and do not contain SQL.
- `TcpServerLifecycle` runs the blocking TCP accept loop on its own Spring-managed thread. HTTP and TCP shut down through their respective lifecycles.

## Runtime defaults

- REST: `127.0.0.1:8080`
- TCP: `127.0.0.1:5050`
- Worker heartbeat timeout: 30 seconds; timeout sweep: 5 seconds
- Task maximum attempts: 3
- TCP frames: 1 MiB; batches: up to 500 events
- REST pages: default 50 items; maximum 1,000

All defaults can be configured with environment variables or JVM properties. See [SETUP_GUIDE.md](SETUP_GUIDE.md).

## Explicit implementation limits

The Java worker registry, REST task protocol, SQLite queue, mock worker, and external-process boundary are implemented and tested. OpenMPI is not installed or available in the inspected environment, and no `nvcc` executable was found. The process adapters therefore do not prove that an MPI executable or CUDA detector is operational. Person 2's exact detector input semantics and result meanings still require coordination before real alerts or native detection claims are added.
