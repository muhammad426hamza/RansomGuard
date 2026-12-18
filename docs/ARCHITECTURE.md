# RansomGuard Backend Architecture

## Runtime overview

    Endpoint agent or sample client
          | NDJSON TCP 5050
       TcpServer
          | bounded frame
       EventValidator and EventProcessor
          | validated message
       PersistentEventHandler
          | one SQLite transaction
       SQLite event and task tables
          | durable task
       WorkerRegistry and task services <-- REST 8080 --> Dashboard or worker
          | versioned result
       ResultCollector
          | transaction
       SQLite results and attempt history

## Components

- TcpServer retains the legacy endpoint hello and version 1 EVENT_BATCH protocols. It uses bounded client handling, socket timeouts, frame limits, persistence-aware acknowledgements, and loopback binding.
- EventValidator parses and validates messages; EventProcessor invokes the configured event handler only after validation.
- PersistentEventHandler writes endpoint state, batch identity, event rows, and eligible file-activity analysis work atomically. Exact batch retries do not duplicate events or tasks.
- DatabaseManager opens short-lived SQLite connections, enables foreign keys, a busy timeout, and WAL mode, and applies additive schema versions 1 and 2. Version 2 adds analysis sessions and tags existing rows without deleting evidence.
- AnalysisSessionRepository serializes session changes and analysis writes through SQLite's writer lock. Reset is one transaction, refuses active PENDING/ASSIGNED/RUNNING work, and changes only the active-session pointer and session timestamps. Previous event, alert, task, attempt, and result rows remain available as evidence.
- WorkerRegistry persists workers and heartbeats. A scheduled sweep expires stale workers and releases their task leases transactionally.
- AnalysisTaskRepository is the durable queue and attempt-history store. Claims are atomic and one task lease is permitted per worker.
- ResultCollector validates versioned result envelopes and stores one final result per task. Identical retries are idempotent; conflicting results are rejected.
- DetectionEngine separates task processing from concrete engines. The mock and `OPENMPI_SIMULATED` are synthetic. `PROCESS` invokes the optional native JSON worker; `OPENMPI` runs endpoint-sample feature analysis across OpenMPI CPU ranks; `MSMPI` runs Windows Microsoft MPI CPU ranks; and `MSMPI_CUDA` requires CUDA on its configured GPU ranks and uses CPU work on the remaining ranks. CUDA-capable modes fail instead of silently claiming GPU execution when CUDA is unavailable. Native outputs are experimental risk signals rather than verdicts.
- REST controllers expose persisted endpoint/event/alert data, worker/task lifecycle, and actual SQLite statistics. Controllers call repositories/services and contain no SQL. Events, alerts, task queue values, results, and processing-time statistics are filtered to the active session; endpoint and worker registrations remain global.
- Administrative Reset Analysis uses a Spring Security server-side HTTP session and cookie-based CSRF protection. The password comes from `RANSOMGUARD_ADMIN_PASSWORD`; when unset, reset is disabled. Existing worker and unauthenticated API POST routes retain their existing protocol behavior; CSRF is required for administrator login, reset, and logout.
- TcpServerLifecycle runs the blocking TCP accept loop on a separate Spring-managed thread, so HTTP startup is independent. Spring closes HTTP gracefully and stops the TCP lifecycle during shutdown.

## Defaults and safety

REST binds to 127.0.0.1:8080; TCP binds to 127.0.0.1:5050. TCP defaults to ten handler threads, forty queued clients, a thirty-second socket timeout, a 1 MiB frame limit, and at most 500 events per batch. REST page size defaults to 50 and is capped at 1,000. Worker heartbeat timeout is 30 seconds, sweep interval is 5 seconds, and task attempts default to three. See SETUP_GUIDE.md.

The event, task metadata, and result list APIs remove known sample-bearing fields before serialization. Validated event payloads and task inputs remain stored unchanged so an assigned worker can process them; the worker claim response is the only read route that returns task input JSON. HTTP stays loopback-only by default. Reset is protected with an administrator session and CSRF; read-only and worker routes are still unauthenticated.

Keep both listeners local unless a separate deployment security design is approved. Alerts are not inferred from event input or simulation output.

## Native integration limits

The Java task protocol invokes `rg_json_worker` or `rg_mpi_json_worker` through bounded process adapters. Both consume only samples already present in task input and never read endpoint file paths. MPI partitions actual sample bytes across ranks, aggregates feature rows and event metrics, then calls the existing scorer once on rank 0. Windows CUDA 13.5, the native CUDA worker, Windows MS-MPI CPU tests, one-GPU-rank hybrid parity, and Java-to-MS-MPI/CUDA integration have been verified on the RTX A2000. OpenMPI remains available as a CPU-only WSL path. See DISTRIBUTED_DESIGN.md, NATIVE_ENGINE_HANDOFF.md, `native/mpi/README.md`, and CUDA_INTEGRATION.md.
