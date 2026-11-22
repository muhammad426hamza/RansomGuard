# Distributed Task Management

## Task creation and persistence

For a successfully validated version 1 batch, the master creates one task when the batch contains `FILE_CREATED`, `FILE_MODIFIED`, `FILE_RENAMED`, `FILE_DELETED`, or `SUSPICIOUS_ACTIVITY`. Legacy hello messages and endpoint-only lifecycle batches do not create analysis tasks.

The task input is a versioned `ANALYSIS_REQUEST` JSON record containing the task ID, source agent and batch IDs, and the validated events. The task has a unique `(source_agent_id, source_batch_id)` key. Event, endpoint, batch, and task rows are committed in one SQLite transaction. An exact batch retry cannot create another task. Failure during task creation rolls back the event transaction, so TCP success acknowledgement means the durable work item exists too.

## Queue and assignment

The queue is SQLite-backed rather than process memory, so pending tasks survive a master restart. Workers use `POST /api/v1/workers/{workerId}/tasks/claim`. In a single transaction, the repository:

1. Changes the worker from ONLINE to BUSY.
2. Selects the oldest eligible PENDING task.
3. Assigns the task and increments its attempt count.
4. Appends an `analysis_task_attempts` history row.

Claims from multiple workers are safe under concurrent requests. A worker can hold one task at a time. No pending task results in `{"status":"IDLE","task":null}` and leaves the worker ONLINE.

## State and retry behavior

Task states are `PENDING`, `ASSIGNED`, `RUNNING`, `COMPLETED`, and `FAILED`. A worker starts a lease with `/start`, then submits either a result or a failure. `RANSOMGUARD_TASK_MAX_ATTEMPTS` defaults to 3 and accepts values from 1 to 20.

When a worker reports ERROR, shuts down, or misses its heartbeat timeout, active task attempts are recorded as REQUEUED when retries remain. Exhausted tasks become FAILED. Task attempt history preserves the worker, assignment/start/finish timestamps, status, and failure reason. A heartbeat timeout marks the worker OFFLINE and releases its leases in the same transaction.

## Result contract

Workers POST results to `/api/v1/workers/{workerId}/tasks/{taskId}/result`:

```json
{
  "synthetic": true,
  "processingDurationMillis": 12,
  "result": {
    "schemaVersion": 1,
    "analysisMode": "SIMULATED",
    "engine": "mock",
    "detectionPerformed": false,
    "synthetic": true,
    "output": {"classification":"SYNTHETIC_SIMULATION"}
  }
}
```

The result must identify the schema, engine, mode, detectionPerformed flag, synthetic flag, and structured output. Simulated results must be synthetic and must not claim detection. Result bodies are limited to 64 KiB and durations to one day. The first valid result, task completion, attempt completion, and worker ONLINE transition are stored in one transaction. Repeating an identical result is idempotent; a different result for a completed task returns `409 TASK_CONFLICT`.

Results do not automatically create alerts. Alerts remain empty until an agreed detector explicitly stores one through `AlertRepository`.

## Task API

- `GET /api/v1/tasks?status=PENDING&limit=50&offset=0` — paginated task list; status filter optional.
- `GET /api/v1/tasks/{taskId}` — task details and current state.
- `GET /api/v1/tasks/{taskId}/attempts` — durable attempt history.
- `GET /api/v1/tasks/{taskId}/result` — final result, or 404 before completion.
- `POST /api/v1/workers/{workerId}/tasks/{taskId}/start` — transition ASSIGNED to RUNNING.
- `POST /api/v1/workers/{workerId}/tasks/{taskId}/failure` — fail/requeue an owned attempt.

All task list pages use the common JSON pagination envelope. Task and worker status totals are exposed at `GET /api/v1/statistics`.
