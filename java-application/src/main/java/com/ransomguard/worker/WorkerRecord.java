package com.ransomguard.worker;

import java.time.Instant;
import java.util.List;

public record WorkerRecord(
        String workerId,
        String name,
        List<String> capabilities,
        WorkerStatus status,
        Instant registeredAt,
        Instant lastHeartbeatAt) {
    public WorkerRecord {
        capabilities = List.copyOf(capabilities);
    }
}
