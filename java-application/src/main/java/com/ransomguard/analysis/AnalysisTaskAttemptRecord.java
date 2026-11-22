package com.ransomguard.analysis;

import java.time.Instant;

public record AnalysisTaskAttemptRecord(
        String taskId,
        int attemptNumber,
        String workerId,
        String status,
        Instant assignedAt,
        Instant startedAt,
        Instant finishedAt,
        String errorMessage) {
}
