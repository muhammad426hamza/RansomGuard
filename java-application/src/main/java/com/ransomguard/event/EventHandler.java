package com.ransomguard.event;

@FunctionalInterface
public interface EventHandler {
    /** Persists or otherwise handles the full message and returns the number of events accepted. */
    int handle(EndpointMessage message) throws Exception;
}
