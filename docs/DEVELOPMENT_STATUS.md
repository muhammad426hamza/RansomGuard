# Development Status

Last updated: 2026-11-21

## Completed

- Preserved the existing Maven project, Java master entry point, and default legacy endpoint hello.
- Added a versioned `EVENT_BATCH` contract alongside the legacy message and normalized both into one event model.
- Added Jackson JSON parsing, schema/type validation, duplicate-key rejection, UTF-8 and message limits, and extensible event payload retention.
- Added a bounded loopback TCP server with a bounded worker queue, socket read timeout, JSON responses, and graceful shutdown.
- Added SQLite endpoint, batch, event, and alert storage. Endpoint and event writes commit in one transaction; exact batch retries are idempotent.
- Updated the sample endpoint client to wait for an acknowledgement and added an optional `--batch` synthetic demo mode.
- Added unit and integration tests for message validation, persistence, rollback, idempotency, TCP framing/acknowledgements, timeouts, oversize rejection, and shutdown.
- Added architecture, protocol, database, API status, setup, distributed design, and CUDA handover documentation.

## Verification

- Baseline `mvn verify`: passed before changes; no tests existed at baseline.
- Current `mvn verify`: 12 tests passed, 0 failures, 0 errors; JAR packaging succeeded.
- Verification used Maven 3.10.1 with the installed JDK 21 by setting `JAVA_HOME` for the Maven process only. The terminal defaults to Java 24, but Java 21 is installed and was used for the final build and test run.

## Not implemented

- REST endpoints and OpenAPI document generation.
- MPI workers, CUDA kernels, JNI/native service, and CPU/GPU/MPI benchmarks.
- Authentication or remote TCP deployment; the listener is intentionally loopback-only.
- Versioned SQLite migrations.

## Current defaults

- TCP: loopback port 5050, 10 workers, 40 queued clients, 30 second client read timeout.
- Protocol: UTF-8 NDJSON, maximum frame 1 MiB, maximum 500 events per batch.
- Database: `data/ransomguard.db` relative to working directory, configurable with `ransomguard.db.path`.

## Next step

Implement the read-only REST API over the existing repositories, with pagination, validation, status reporting, and documentation. Keep MPI and CUDA work separate until Windows toolchain availability and the exact Person 2 native interface are confirmed.
