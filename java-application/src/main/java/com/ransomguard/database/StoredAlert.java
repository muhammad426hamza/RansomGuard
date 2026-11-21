package com.ransomguard.database;

public record StoredAlert(
        long id,
        String agentId,
        Long eventId,
        String severity,
        Double riskScore,
        String summary,
        String createdAtUtc,
        String detailsJson) {
}
