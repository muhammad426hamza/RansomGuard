package com.ransomguard.api;

import com.ransomguard.analysis.AnalysisTaskRecord;
import com.ransomguard.analysis.AnalysisTaskStatus;

import java.time.Instant;

/** Read-only task metadata; task input may contain endpoint samples and is worker-only. */
public record AnalysisTaskResponse(
        String taskId,
        String sourceAgentId,
        String sourceBatchId,
        AnalysisTaskStatus status,
        String assignedWorkerId,
        int attempts,
        int maxAttempts,
        Instant createdAt,
        Instant updatedAt,
        Instant startedAt,
        Instant completedAt,
        String lastError) {

    public static AnalysisTaskResponse from(AnalysisTaskRecord task) {
        return new AnalysisTaskResponse(task.taskId(), task.sourceAgentId(), task.sourceBatchId(), task.status(),
                task.assignedWorkerId(), task.attempts(), task.maxAttempts(), task.createdAt(), task.updatedAt(),
                task.startedAt(), task.completedAt(), task.lastError());
    }
}
