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
- DatabaseManager opens short-lived SQLite connections, enables foreign keys, a busy timeout, and WAL mode, and applies additive schema version 1.
- WorkerRegistry persists workers and heartbeats. A scheduled sweep expires stale workers and releases their task leases transactionally.
- AnalysisTaskRepository is the durable queue and attempt-history store. Claims are atomic and one task lease is permitted per worker.
- ResultCollector validates versioned result envelopes and stores one final result per task. Identical retries are idempotent; conflicting results are rejected.
- DetectionEngine separates task processing from a concrete engine. The mock is synthetic and never claims detection. External process adapters are bounded seams, not native implementation evidence.
- REST controllers expose persisted endpoint/event/alert data, worker/task lifecycle, and actual SQLite statistics. Controllers call repositories/services and contain no SQL.
- TcpServerLifecycle runs the blocking TCP accept loop on a separate Spring-managed thread, so HTTP startup is independent. Spring closes HTTP gracefully and stops the TCP lifecycle during shutdown.

## Defaults and safety

REST binds to 127.0.0.1:8080; TCP binds to 127.0.0.1:5050. TCP defaults to ten handler threads, forty queued clients, a thirty-second socket timeout, a 1 MiB frame limit, and at most 500 events per batch. REST page size defaults to 50 and is capped at 1,000. Worker heartbeat timeout is 30 seconds, sweep interval is 5 seconds, and task attempts default to three. See SETUP_GUIDE.md.

There is no authentication. Keep both listeners local unless a separate security design is approved. Alerts are not inferred from event input or simulation output.

## Native integration limits

The Java task protocol and process adapters prepare an integration point for the native team. OpenMPI and CUDA code are not part of this Java build, and neither native execution path has been compiled or measured. See DISTRIBUTED_DESIGN.md and CUDA_INTEGRATION.md.
