package com.ransomguard.analysis;

public record AnalysisInputEvent(String eventType, String occurredAt, String filePath, String payloadJson) {
}
