package com.ransomguard.analysis;

import java.util.List;

/** Versioned JSON boundary passed to a simulated or external analysis process. */
public record AnalysisRequest(
        int schemaVersion,
        String messageType,
        String taskId,
        String agentId,
        String batchId,
        List<AnalysisInputEvent> events) {
    public AnalysisRequest {
        events = List.copyOf(events);
    }
}
