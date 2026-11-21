package com.ransomguard.event;

public class EventValidationException extends Exception {
    public EventValidationException(String message) {
        super(message);
    }

    public EventValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
