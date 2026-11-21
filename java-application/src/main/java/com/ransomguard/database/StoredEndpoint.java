package com.ransomguard.database;

public record StoredEndpoint(String agentId, String firstSeenUtc, String lastSeenUtc, String status) {
}
