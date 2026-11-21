package com.ransomguard.database;

public record StoredEvent(
        long id,
        String agentId,
        String batchId,
        int eventIndex,
        String eventType,
        String occurredAtUtc,
        String receivedAtUtc,
        String filePath,
        String payloadJson) {
}
