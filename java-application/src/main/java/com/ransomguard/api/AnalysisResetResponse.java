package com.ransomguard.api;

import java.time.Instant;

public record AnalysisResetResponse(
        String status,
        String previousSessionId,
        String activeSessionId,
        Instant sessionStartedAtUtc,
        boolean previousEvidencePreserved) {
}
