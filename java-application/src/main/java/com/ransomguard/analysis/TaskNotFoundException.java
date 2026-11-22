package com.ransomguard.analysis;

public final class TaskNotFoundException extends RuntimeException {
    public TaskNotFoundException(String taskId) {
        super("Analysis task was not found: " + taskId);
    }
}
