package com.ransomguard.analysis;

import java.time.Instant;

public record AnalysisTaskRecord(
        String taskId,
        String sourceAgentId,
        String sourceBatchId,
        String inputJson,
        AnalysisTaskStatus status,
        String assignedWorkerId,
        int attempts,
        int maxAttempts,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt,
        String lastError) {
}
