package com.ransomguard.analysis;

public final class DetectionEngineException extends Exception {
    public DetectionEngineException(String message) {
        super(message);
    }

    public DetectionEngineException(String message, Throwable cause) {
        super(message, cause);
    }
}
