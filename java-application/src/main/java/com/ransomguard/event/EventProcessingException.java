package com.ransomguard.event;

public class EventProcessingException extends Exception {
    public EventProcessingException(String message, Throwable cause) {
        super(message, cause);
    }
}
