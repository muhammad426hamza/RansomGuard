package com.ransomguard.database;

/** Reset is refused while the active session still has work that can produce results. */
public final class ActiveAnalysisTasksException extends RuntimeException {
    public ActiveAnalysisTasksException(String message) {
        super(message);
    }
}
