# Event Schema and TCP Protocol

## Framing

The TCP protocol uses UTF-8 newline-delimited JSON (one complete JSON object per line). A connection may send more than one message. The current listener binds to loopback port 5050 by default. It enforces a 1 MiB maximum frame size and closes a client that exceeds it.

## Legacy compatibility

The original endpoint hello remains accepted:

```json
{"agentId":"PC-01","event":"ENDPOINT_CONNECTED"}
```

The `event` value must be one of the supported event types. Since the legacy form has no batch ID or timestamp, the server assigns a unique `legacy-...` batch ID and uses its receive time. The event is stored before the server sends an acknowledgement.

## Version 1 batch envelope

```json
{
  "schemaVersion": 1,
  "messageType": "EVENT_BATCH",
  "agentId": "PC-01",
  "batchId": "BATCH-001",
  "generatedAt": "2026-11-21T12:00:00Z",
  "events": [
    {
      "eventType": "FILE_MODIFIED",
      "occurredAt": "2026-11-21T11:59:58Z",
      "filePath": "C:/RansomGuard-Demo/example.txt",
      "details": {"source": "synthetic-demo"}
    }
  ]
}
```

Required envelope fields are `schemaVersion` (currently exactly `1`), `messageType` (exactly `EVENT_BATCH`), `agentId`, `batchId`, `generatedAt`, and `events`. `agentId` and `batchId` must be nonblank and no longer than 128 characters. `generatedAt` and provided `occurredAt` values must be ISO-8601 UTC instants, for example `2026-11-21T12:00:00Z`. `events` must be an array with at most 500 entries; an empty array is valid.

Each event must be an object with a supported `eventType`. `occurredAt` is optional and defaults to the batch `generatedAt`. `filePath` is optional and limited to 4,096 characters. Additional event fields are accepted and retained in `payload_json` for forward compatibility. The endpoint team should coordinate optional fields and timestamp semantics before relying on them across versions.

Supported `eventType` values:

- `ENDPOINT_CONNECTED`
- `FILE_CREATED`
- `FILE_MODIFIED`
- `FILE_RENAMED`
- `FILE_DELETED`
- `SUSPICIOUS_ACTIVITY`
- `ENDPOINT_DISCONNECTED`

The JSON parser rejects malformed JSON and duplicate object keys. Unknown event types and unsupported schema versions are rejected.

## Acknowledgements and retries

After a successful database commit, the server returns one JSON line:

```json
{"status":"ACK","schemaVersion":1,"agentId":"PC-01","batchId":"BATCH-001","acceptedEvents":1}
```

Validation failures return `status: ERROR` with code `VALIDATION_ERROR`. An oversized frame returns `MESSAGE_TOO_LARGE`. A persistence failure returns `PERSISTENCE_FAILED`; no success acknowledgement is sent. Exact batch retries are safe: `(agentId, batchId)` is an idempotency key, and reusing that key with different content is rejected. Legacy messages receive a generated batch ID in their acknowledgement.

The sample client defaults to the unchanged legacy format. `EndpointClient --batch` sends a synthetic event message for local demonstration and does not create or modify a real file.
