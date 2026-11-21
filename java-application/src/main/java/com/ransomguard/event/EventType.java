package com.ransomguard.event;

import java.util.Arrays;

/** Event types shared by endpoint clients and the master server. */
public enum EventType {
    ENDPOINT_CONNECTED,
    FILE_CREATED,
    FILE_MODIFIED,
    FILE_RENAMED,
    FILE_DELETED,
    SUSPICIOUS_ACTIVITY,
    ENDPOINT_DISCONNECTED;

    public static EventType fromWireValue(String value) {
        return Arrays.stream(values())
                .filter(type -> type.name().equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported event type: " + value));
    }
}
