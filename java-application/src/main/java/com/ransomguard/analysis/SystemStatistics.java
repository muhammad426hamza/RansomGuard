package com.ransomguard.analysis;

public record SystemStatistics(
        long totalWorkers,
        long onlineWorkers,
        long busyWorkers,
        long offlineWorkers,
        long errorWorkers,
        long pendingTasks,
        long assignedTasks,
        long runningTasks,
        long completedTasks,
        long failedTasks,
        long totalEvents,
        long processedBatches,
        double averageTaskProcessingMillis,
        String activeSessionId,
        String activeSessionStartedAtUtc) {
}
