package com.ransomguard.worker;

public final class WorkerNotFoundException extends RuntimeException {
    public WorkerNotFoundException(String workerId) {
        super("Worker was not found: " + workerId);
    }
}
