package com.ransomguard.api;

public record HealthResponse(String status, String database, String tcp, String workerRegistry, String taskQueue) {
}
