# Person 1 → Person 3 integration handoff

## Contract reconciliation

The Person 1 brief uses CREATE/MODIFY/DELETE, relativePath and observedAt; the current backend validates FILE_CREATED/FILE_MODIFIED/FILE_DELETED, filePath and occurredAt. The endpoint sends the latter as canonical fields, retaining the original relativePath and observedAt as optional metadata. No server validator edits required. File paths are relative to the explicitly configured agent directory, never absolute paths. FILE_RENAMED is not emitted (rename is not guaranteed by WatchService).

Example newline-delimited UTF-8 JSON (the agent writes one line, followed by LF):

```json
{"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01","batchId":"BATCH-001","generatedAt":"2026-11-19T12:00:00Z","events":[{"eventId":"EVT-001","relativePath":"documents/report.txt","filePath":"documents/report.txt","eventType":"FILE_MODIFIED","observedAt":"2026-11-19T12:00:00Z","occurredAt":"2026-11-19T12:00:00Z","sizeBytes":1024,"isCanary":false,"source":"watch"}]}
```

`source` is watch, rescan or agent; rescan events are inferred differences, not directly observed native notifications. `sizeBytes` may be null when unavailable; for deletion it is the last known size. `isCanary` is true for paths under `canaries/` by explicit lab convention only. No real canary generation is performed. `sampleBase64` is optional (max 16384 decoded bytes per event) and absent for deletion. Sample metadata is retained in payloadJson; downstream engines must explicitly agree to interpret it. Lifecycle events have no filePath. Client sends ENDPOINT_CONNECTED at start.

Server ACK after persistence:

```json
{"status":"ACK","schemaVersion":1,"agentId":"PC-01","batchId":"BATCH-001","acceptedEvents":1}
```

A batch is capped at 16 events and checked against the 1 MiB server limit. One batch in flight at a time; event order preserved within a batch. On network failure, missing/mismatched ACK or PERSISTENCE_FAILED, retry the identical serialized bytes with 500ms exponential backoff capped at 30s. Other ERROR responses stop processing. Existing backend idempotency `(agentId,batchId)` is required for safe retries. No delivery guarantee across process restarts.

## REST dashboard

| Brief route | Implemented route used |
|---|---|
| /api/v1/status | /api/v1/health |
| /api/v1/endpoints | /api/v1/endpoints?limit=100 |
| /api/v1/alerts | /api/v1/alerts?limit=100 |
| /api/v1/performance | /api/v1/statistics |
| File activity | /api/v1/events?limit=100 |

Tables show up to 100 recent records (not complete history). Registered endpoints total comes from pagination; status is the backend's stored state. Worker/task counts and average duration use real statistics. No invented GPU/MPI telemetry or alerts. UI uses textContent, not HTML injection of server strings.

## Secure LAN deployment — pending backend work

Do not expose current backend to LAN. It binds loopback and does not authenticate clients. Client config rejects non-loopback plaintext. Person 3 must provide an approved TLS listener/gateway requiring client certificates and authorize each certificate for the corresponding agent ID. Only after that is implemented, configure `server.tls=true`, hostname and port. Example JVM options (use dedicated lab CA and appropriately protected client PKCS12 store):

```text
java -Djavax.net.ssl.trustStore=lab-trust.p12 -Djavax.net.ssl.trustStoreType=PKCS12 -Djavax.net.ssl.keyStore=agent-client.p12 -Djavax.net.ssl.keyStoreType=PKCS12 -jar target/endpoint-agent-1.0.0.jar config/agent.properties
```

Configure store passwords securely at launch using your approved secret-handling method; never commit passwords or private keys. The gateway must enforce mTLS, certificate-to-agent authorization and rate limits. Secure dashboard HTTP separately. Until then use only the default local test configuration. No plaintext authentication token is added to the existing protocol.

## Handoff acceptance checklist (not yet verified end-to-end)

1. Run Maven tests on both projects; start the existing master and agent.
2. Create, modify and delete only benign synthetic test files; verify ACKs, stored events, relative paths, event type, timestamps and sizes via `/api/v1/events`.
3. Stop/restart master during an event batch; verify retry and no duplicated persisted batch IDs. JUnit mock-peer test exercises lost ACK (not executed in generation environment).
4. Verify backend creates analysis tasks for file-activity batches and that worker results are consumed using existing APIs.
5. Open dashboard, check refresh, error states, worker/task counts, alert display and browser console.
6. Coordinate secure LAN/TLS, heartbeat/disconnect, durable buffering and actual GPU telemetry before deployment or claiming all Person 1 requirements complete.
