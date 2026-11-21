package com.ransomguard.event;

import java.time.Instant;

/** A validated event, with its original JSON retained for forward-compatible fields. */
public record EndpointEvent(
        EventType eventType,
        Instant occurredAt,
        String filePath,
        String payloadJson) {
}
