# API Specification and Status

## Current implemented interface: TCP

The current backend exposes the local TCP interface on loopback port 5050. It accepts the legacy hello and version 1 `EVENT_BATCH` messages, with newline-delimited JSON framing. Message limits, acknowledgements, and error codes are defined in [EVENT_SCHEMA.md](EVENT_SCHEMA.md).

An `ACK` is returned only after the message has been committed to SQLite. Validation errors return `VALIDATION_ERROR`; database failures return `PERSISTENCE_FAILED` and do not return a success status.

## REST API status

No HTTP server is currently included. The following endpoints are planned for a later REST milestone; they are specifications, not implemented routes.

| Method and path | Planned response |
| --- | --- |
| `GET /api/v1/status` | Server state, schema version, database readiness |
| `GET /api/v1/endpoints?limit=50&offset=0` | Paginated endpoint records |
| `GET /api/v1/events?limit=50&offset=0` | Paginated event records, with optional endpoint/type/time filters |
| `GET /api/v1/alerts?limit=50&offset=0` | Paginated stored alerts |
| `GET /api/v1/performance` | Actual collected processing/benchmark measurements only |

Planned pagination defaults to `limit=50`, `offset=0`, with a maximum page size of 1,000. The eventual HTTP layer should return JSON, validate query parameters, use correct HTTP status codes, and avoid presenting `SUSPICIOUS_ACTIVITY` as a confirmed detection by itself. API implementation and OpenAPI documentation belong to the next backend milestone.
