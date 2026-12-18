# SQLite Database Schema

## Location and connections

When started from java-application, the default database is java-application/data/ransomguard.db. Set the ransomguard.db.path system property or RANSOMGUARD_DB_PATH to select another location. DatabaseManager creates missing parent directories, enables SQLite foreign keys, applies a 5 second busy timeout, and enables WAL mode during initialization. Repository operations use short-lived JDBC connections and prepared statements.

Schema version is tracked by PRAGMA user_version. Version 1 adds worker and analysis-task storage to the existing endpoint/event/alert schema. Version 2 adds analysis-session tables and session identifiers for event batches, events, alerts, and tasks; existing rows are backfilled to the initial session. Both migrations run transactionally and do not drop existing evidence. DatabaseManager.isHealthy() checks the expected tables and schema version.

## Endpoint and event tables

### endpoints

| Column | Meaning |
| --- | --- |
| agent_id | Endpoint identifier and primary key |
| first_seen_utc | Time the endpoint was first stored |
| last_seen_utc | Time of the latest accepted message |
| status | CONNECTED, DISCONNECTED, or UNKNOWN |

### event_batches

Composite primary key (agent_id, batch_id). Stores the SHA-256 of normalized message content and receive time. It is the idempotency key for versioned event batches. An exact retry is safe; reuse with changed content is rejected.

### events

One row per event: database ID, endpoint, batch ID, event index, type, occurrence time, receive time, optional path, and original event JSON. (agent_id, batch_id, event_index) is unique. Event rows reference both their endpoint and batch. Indexes support recent-event retrieval by endpoint/time and event type/time.

### alerts

Stores alert ID, endpoint, optional event ID, severity, optional risk score, summary, creation time, and details JSON. Only a detector or another explicit writer creates alert rows. SUSPICIOUS_ACTIVITY ingestion alone never creates a detection alert.

## Worker and analysis tables (schema version 1)

### workers

Stores server-assigned worker ID, name, JSON capabilities, constrained status (ONLINE, BUSY, OFFLINE, or ERROR), registration time, and last heartbeat.

### analysis_tasks

Stores one durable task per unique (source_agent_id, source_batch_id). A task references its source event batch, bounded input JSON, task status, optional assigned worker, attempt and retry limit, creation/update/start/completion times, and last error. Task states are PENDING, ASSIGNED, RUNNING, COMPLETED, and FAILED.

### analysis_task_attempts

Stores each assignment attempt, worker, state, assignment/start/finish times, and optional failure reason. History is retained when a task is requeued or exhausted.

### analysis_results

Stores at most one final result per task, the worker that submitted it, JSON result envelope, synthetic flag, processing duration, and collection time.

## Analysis sessions (schema version 2)

### analysis_sessions and active_analysis_session

`analysis_sessions` stores each session ID, start time, and optional end time. The singleton `active_analysis_session` row points to the session used for new work. The `analysis_session_id` columns on `event_batches`, `events`, `alerts`, and `analysis_tasks` scope current dashboard queries while retaining historical rows. Results and attempt history inherit the task's session through their foreign-key relationship.

## Transaction boundaries

- Event endpoint update, batch identity, all event rows, and any eligible analysis task are persisted in a single transaction.
- A successful TCP ACK is sent only after that transaction commits.
- Worker claim updates the worker state, assigns a pending task, and adds attempt history atomically.
- Heartbeat expiry, worker status change, and active lease release are committed together.
- Result persistence, attempt completion, task completion, and worker return to ONLINE are committed together.
- Reset acquires the SQLite writer reservation, checks the active queue for PENDING/ASSIGNED/RUNNING tasks, closes the old session, inserts the new session, and changes the active pointer in one transaction. Any failure rolls the transition back. Endpoint and worker rows are outside analysis-session scope and are retained.
- Event batches, tasks, results, alerts, and reset serialize on the same SQLite write lock before reading the active session, preventing a concurrent submission from crossing session boundaries.

## Query bounds and future migrations

Repository list operations cap page size at 1,000 and use parameterized LIMIT/OFFSET. Continue schema changes with additive, versioned migrations. Back up database files before a future migration that changes or removes persisted fields.
