package com.ransomguard.analysis;

import java.time.Instant;

public record AnalysisTaskResult(
        String taskId,
        String workerId,
        String resultJson,
        boolean synthetic,
        long processingDurationMillis,
        Instant collectedAt) {
}
