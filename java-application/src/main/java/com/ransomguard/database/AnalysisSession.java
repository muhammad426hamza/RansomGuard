package com.ransomguard.database;

import java.time.Instant;

/** A durable analysis window whose evidence remains stored after it is closed. */
public record AnalysisSession(String sessionId, Instant startedAtUtc, Instant endedAtUtc) {
}
