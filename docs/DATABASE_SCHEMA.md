# SQLite Database Schema

## Location and connection behavior

When the server runs with `java-application` as its working directory, the default database is `java-application/data/ransomguard.db`. Set `-Dransomguard.db.path=<path>` to choose another location. `DatabaseManager` creates missing parent directories, initializes tables and indexes, enables SQLite foreign keys and sets a 5 second busy timeout on each connection. SQLite WAL mode is enabled during initialization.

Each repository operation opens a short-lived JDBC connection. Persisting one message uses a single transaction for the endpoint update, batch identity, and its events. The TCP acknowledgement is written only after commit succeeds.

## Tables

### `endpoints`

| Column | Meaning |
| --- | --- |
| `agent_id` | Endpoint identifier and primary key |
| `first_seen_utc` | Time the endpoint was first stored |
| `last_seen_utc` | Time of the latest accepted message |
| `status` | `CONNECTED`, `DISCONNECTED`, or `UNKNOWN` |

### `event_batches`

Composite primary key `(agent_id, batch_id)`. Stores the SHA-256 of normalized message content and the receive time. This makes exact retries idempotent and detects accidental reuse of an idempotency key with changed content.

### `events`

Stores one row per event: database ID, endpoint, batch ID, event index, event type, occurrence time, receive time, optional path, and original event JSON. `(agent_id, batch_id, event_index)` is unique. Event rows reference both their endpoint and batch.

Indexes support recent-event retrieval by endpoint/time and event type/time.

### `alerts`

Stores alert ID, endpoint, optional event ID, severity, optional risk score, summary, creation time, and details JSON. The TCP event handler does not infer or create alerts; a future detector must explicitly persist them through `AlertRepository`.

An index supports recent-alert retrieval. All variable values in repository queries and inserts use JDBC prepared statements. Retrieval methods use `limit` and `offset`, with limits capped at 1,000.

## Current limits

Schema creation uses `CREATE TABLE IF NOT EXISTS`; there is no migration framework yet. This schema is the first persisted backend schema. Add versioned migrations before distributing database files across incompatible releases.
