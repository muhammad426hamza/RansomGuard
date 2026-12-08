package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.ransomguard.analysis.AnalysisTaskResult;

import java.time.Instant;

public record AnalysisTaskResultResponse(
        String taskId,
        String workerId,
        JsonNode result,
        boolean synthetic,
        long processingDurationMillis,
        Instant collectedAt) {
    public static AnalysisTaskResultResponse from(AnalysisTaskResult result, JsonNode json) {
        return new AnalysisTaskResultResponse(result.taskId(), result.workerId(),
                PublicJsonSanitizer.redactSampleData(json),
                result.synthetic(), result.processingDurationMillis(), result.collectedAt());
    }
}
