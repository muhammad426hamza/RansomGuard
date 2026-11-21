package com.ransomguard.event;

import java.time.Instant;
import java.util.List;

/** Normalized form of either a versioned event batch or the legacy endpoint hello. */
public record EndpointMessage(
        int schemaVersion,
        String agentId,
        String batchId,
        Instant generatedAt,
        boolean legacy,
        List<EndpointEvent> events) {

    public EndpointMessage {
        events = List.copyOf(events);
    }
}
