# REST API Specification

## Base address

The HTTP API uses versioned routes under `/api/v1`. Spring Boot listens on `127.0.0.1:8080` by default. The existing TCP endpoint protocol remains on loopback port 5050; HTTP does not change TCP framing or event messages.

All API responses use JSON with `Content-Type: application/json`. List endpoints accept `limit` and `offset` query parameters:

- `limit`: defaults to 50; must be between 1 and 1,000.
- `offset`: defaults to 0; must be zero or greater.

Paginated responses use this shape:

```json
{
  "items": [],
  "pagination": {
    "limit": 50,
    "offset": 0,
    "total": 0,
    "hasMore": false
  }
}
```

`items` contains rows returned by the existing SQLite repositories. `total` is the repository count read for the request. `hasMore` is true when `offset + returned item count` is below that total.

## Routes

### `GET /api/v1/health`

Checks that SQLite can be opened and that the versioned event, worker, task, attempt, result, and analysis-session tables exist, and that the TCP listener is active. Worker registry and queue readiness reflect the same database availability. It does not report detection, MPI, or CUDA status.

Healthy response (`200 OK`):

```json
{"status":"UP","database":"UP","tcp":"UP","workerRegistry":"UP","taskQueue":"UP"}
```

Database unavailable or schema incomplete (`503 Service Unavailable`):

```json
{"status":"DOWN","database":"DOWN"}
```

### `GET /api/v1/endpoints`

Reads `StoredEndpoint` records through `EndpointRepository.findAll(limit, offset)`. The pagination total comes from `EndpointRepository.count()`.

Endpoint items contain `agentId`, `firstSeenUtc`, `lastSeenUtc`, and `status`.

### `GET /api/v1/events`

Reads `StoredEvent` records through `EventRepository.findRecent(limit, offset)`. Pagination uses `EventRepository.count()`. Both are scoped to the active analysis session.

Event items contain `id`, `agentId`, `batchId`, `eventIndex`, `eventType`, `occurredAtUtc`, `receivedAtUtc`, `filePath`, and `payloadJson`. `payloadJson` remains a JSON string for compatibility, but the public list response recursively omits `sampleBase64`; the original validated event remains persisted unchanged for downstream worker processing.

### `GET /api/v1/alerts`

Reads only alert rows already stored through `AlertRepository.findRecent(limit, offset)`. The pagination total comes from `AlertRepository.count()`. Both are scoped to the active analysis session. An empty database returns an empty `items` array and a total of zero. This endpoint does not infer or create alerts from endpoint events.

Alert items contain `id`, `agentId`, `eventId`, `severity`, `riskScore`, `summary`, `createdAtUtc`, and `detailsJson`.

## Worker routes

### `POST /api/v1/workers`

Registers a worker and returns `201 Created` with a server-assigned ID. The JSON body requires a non-empty `name` (1–80 printable characters) and accepts up to 32 unique string `capabilities` (each at most 64 characters).

### `GET /api/v1/workers`

Returns paginated worker rows with `workerId`, `name`, `capabilities`, `status`, `registeredAt`, and `lastHeartbeatAt`.

### `GET /api/v1/workers/{workerId}` and `GET /api/v1/workers/{workerId}/status`

Return the worker record or only its current status and last heartbeat. Unknown IDs return `404 WORKER_NOT_FOUND`.

### `POST /api/v1/workers/{workerId}/heartbeat`

Accepts `{"status":"ONLINE"}`. Workers may report `ONLINE`, `BUSY`, or `ERROR`; `OFFLINE` is set by the master after timeout or by a clean `/shutdown` request. An ONLINE heartbeat does not make a worker available while it owns a task.

### `POST /api/v1/workers/{workerId}/tasks/claim`

Atomically claims one task for an ONLINE worker. The JSON response is `{"status":"ASSIGNED","task":{...}}`, or `{"status":"IDLE","task":null}` when no task is available or the worker cannot claim. Only one task lease is allowed per worker.

`POST /api/v1/workers/{workerId}/shutdown` marks the worker OFFLINE and releases an active lease.

## Task routes

- `GET /api/v1/tasks?limit=50&offset=0&status=PENDING` returns a paginated task metadata list. `status` is optional and must be `PENDING`, `ASSIGNED`, `RUNNING`, `COMPLETED`, or `FAILED`. Read-only task responses omit `inputJson`, which may contain endpoint samples.
- `GET /api/v1/tasks/{taskId}` returns task metadata, timestamps, attempt count, current status, and last error, without task input JSON.
- `GET /api/v1/tasks/{taskId}/attempts` returns assignment and retry history.
- `GET /api/v1/tasks/{taskId}/result` returns the final collected result or `404 TASK_NOT_FOUND` until one exists. Known sample-bearing fields (`sampleBase64`, `inputJson`, and `payloadJson`) are removed recursively from public result JSON.
- `POST /api/v1/workers/{workerId}/tasks/{taskId}/start` marks the worker's assigned task RUNNING.
- `POST /api/v1/workers/{workerId}/tasks/{taskId}/result` submits a result envelope. Identical retries are idempotent; conflicting results return `409 TASK_CONFLICT`.
- `POST /api/v1/workers/{workerId}/tasks/{taskId}/failure` reports an attempt failure. Eligible tasks return to PENDING up to the configured retry limit.

Worker claim responses include the assigned task input because the worker needs the bounded samples to analyze. Sample-bearing data is confined to this processing path; event listings, task listings/details, and result responses redact it. Worker routes remain machine-to-machine and unauthenticated for compatibility, so keep the API bound to loopback unless a separate worker authentication design is added. The administrative reset route has session authentication and CSRF protection.

File-activity batches create at most one durable task per `(agentId, batchId)`. Legacy endpoint hellos and endpoint-only lifecycle batches do not create analysis work. Simulated results must be labelled synthetic and set `detectionPerformed` to false. Results do not automatically create alerts.

### `GET /api/v1/analysis-results`

Returns a paginated list of stored result envelopes using `limit` and `offset`. Rows contain `taskId`, `workerId`, `result`, `synthetic`, `processingDurationMillis`, and `collectedAt`. The query reads only the result table and intentionally omits task input JSON, which may contain endpoint sample bytes. The dashboard uses this route to show recent outcomes without fetching those inputs.

### Analysis session and reset routes

`GET /api/v1/admin/csrf` returns the CSRF header name and token and sets the matching `XSRF-TOKEN` cookie. `GET /api/v1/admin/session` returns whether the current browser session is an administrator and whether a password has been configured. Configure `RANSOMGUARD_ADMIN_PASSWORD` before startup; the optional username is `RANSOMGUARD_ADMIN_USERNAME` and defaults to `admin`. If no password is configured, reset stays disabled and the server uses an unguessable random fallback credential.

The dashboard submits credentials as URL-encoded form fields to `POST /api/v1/admin/login`, then uses the server-side HTTP session cookie and CSRF token for reset. Login returns `204 No Content` on success and sanitized `401` JSON on bad credentials. CSRF tokens are required for administrator login, reset, and logout. Other worker/API POST routes retain their existing protocol behavior.

`POST /api/v1/analysis/reset` requires an authenticated `ROLE_ADMIN` session and a valid CSRF header/cookie pair. It creates a new active session in one SQLite transaction and returns `200 OK` with the old and new session IDs, start time, and `previousEvidencePreserved: true`. It never deletes historical events, batches, alerts, tasks, attempts, or results. Endpoint registration, worker registration and heartbeat state remain global. Dashboard events, alerts, analysis tasks, results, and performance values are read only from the active session; workers and endpoints remain visible across resets.

If any active-session task is PENDING, ASSIGNED, or RUNNING, reset returns `409 Conflict` with code `ANALYSIS_RESET_BLOCKED` and counts by state. The active session remains unchanged. Missing administrator authentication returns `401 UNAUTHORIZED`; a missing or invalid CSRF token returns `403 FORBIDDEN`. Task creation, task transitions, result submission, alert writes, and session changes acquire the same SQLite writer lock before reading the active session, so a submission belongs wholly to the old or new session.

## Statistics route

`GET /api/v1/statistics` returns counts read from SQLite: total/online/busy/offline/error workers; pending/assigned/running/completed/failed tasks; stored event and message-batch counts; and average stored task processing duration in milliseconds. The average is zero when no task results exist. No estimated performance values are returned.

## Error responses

Errors use a consistent JSON envelope:

```json
{"error":{"code":"INVALID_PARAMETER","message":"limit must be between 1 and 1000"}}
```

| HTTP status | Code | Meaning |
| --- | --- | --- |
| `400 Bad Request` | `INVALID_PARAMETER` | Non-integer, out-of-range, or invalid pagination input |
| `404 Not Found` | `NOT_FOUND` | Route does not exist |
| `405 Method Not Allowed` | `METHOD_NOT_ALLOWED` | Route supports GET only |
| `401 Unauthorized` | `UNAUTHORIZED` | Administrator session is required for reset |
| `403 Forbidden` | `FORBIDDEN` | Request is not permitted or its CSRF token is invalid |
| `409 Conflict` | `ANALYSIS_RESET_BLOCKED` | Reset cannot start while current-session analysis work is pending, assigned, or running |
| `503 Service Unavailable` | `DATABASE_UNAVAILABLE` | A repository query could not access SQLite |
| `409 Conflict` | `TASK_CONFLICT` | Worker/task state does not allow this transition, or a changed result was already stored |
| `500 Internal Server Error` | `INTERNAL_ERROR` | Unexpected server error; implementation details are not returned |

The listeners are loopback-bound by default. Read-only and worker routes have no authentication; only administrative reset uses session authentication. Do not expose the API or TCP listener on a network interface without an approved deployment security design.

## TCP interface

The local TCP service remains unchanged on port 5050. It accepts the legacy endpoint hello and version 1 `EVENT_BATCH` messages. See [EVENT_SCHEMA.md](EVENT_SCHEMA.md) for framing, validation, and acknowledgement details.
