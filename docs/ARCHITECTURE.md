# RansomGuard Backend Architecture

## Current message path

```mermaid
flowchart LR
    EC[EndpointClient or endpoint agent] -->|UTF-8 JSON line| TCP[TcpServer]
    TCP --> FRAME[BoundedLineReader]
    FRAME --> PROC[EventProcessor]
    PROC --> VAL[EventValidator]
    PROC --> HANDLER[PersistentEventHandler]
    HANDLER --> ER[EventRepository]
    ER --> DB[(SQLite)]
    ER --> ENDR[EndpointRepository]
    TCP -->|ACK after commit| EC
```

The listener and sample client retain the existing local TCP workflow. By default, `EndpointClient` still sends `{"agentId":"PC-01","event":"ENDPOINT_CONNECTED"}`. The server also accepts the versioned `EVENT_BATCH` message described in [EVENT_SCHEMA.md](EVENT_SCHEMA.md).

## Responsibilities

- `TcpServer` binds only to the loopback interface, limits active and queued client work, applies a socket read timeout, frames messages, and owns graceful shutdown.
- `BoundedLineReader` reads one UTF-8 line with a strict byte limit. It rejects malformed UTF-8 and oversized frames before JSON parsing.
- `EventValidator` parses the legacy hello or version 1 batch, checks required fields and supported event types, and converts both forms to `EndpointMessage`.
- `EventProcessor` validates first, then calls the configured `EventHandler`. A handler error is distinct from a validation error so the TCP layer never acknowledges unpersisted input.
- `PersistentEventHandler` connects the processor to `EventRepository`.
- `EventRepository` saves an endpoint update, a batch identity, and all event rows in one SQLite transaction. Exact retries with the same agent, batch ID, and content are idempotent. Reusing a batch ID with changed content is rejected.
- `EndpointRepository` tracks first seen, last seen, and connection status. `AlertRepository` stores alerts from a future detection component; an incoming `SUSPICIOUS_ACTIVITY` event alone does not create a detection alert.
- `DatabaseManager` creates the schema and opens short-lived JDBC connections with foreign keys and a busy timeout enabled.

## Runtime limits and safety

The default server uses 10 worker threads, a queue of 40 accepted connections, a 30 second per-socket read timeout, and a maximum message size of 1 MiB. The event validator caps a batch at 500 events. These are local prototype defaults, not a production deployment profile. No authentication or remote listener is implemented.

The default database path is `data/ransomguard.db`, relative to the process working directory. It can be overridden with the `ransomguard.db.path` system property.

## Integration boundaries

The backend has no REST server, MPI worker, JNI layer, or CUDA library yet. `EventHandler` is the current Java seam for future processing stages. The event payload JSON is retained so additional endpoint-specific fields can be introduced without dropping unrecognized event metadata. The exact native function signatures and analysis features must be agreed with Person 2 before native integration.
