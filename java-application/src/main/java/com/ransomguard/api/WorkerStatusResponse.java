package com.ransomguard.api;

import com.ransomguard.worker.WorkerStatus;

import java.time.Instant;

public record WorkerStatusResponse(String workerId, WorkerStatus status, Instant lastHeartbeatAt) {
}
