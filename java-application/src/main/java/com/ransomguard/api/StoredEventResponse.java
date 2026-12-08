package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.database.StoredEvent;

import java.io.IOException;

/** Event list response retaining validated metadata while redacting endpoint sample bytes. */
public record StoredEventResponse(
        long id,
        String agentId,
        String batchId,
        int eventIndex,
        String eventType,
        String occurredAtUtc,
        String receivedAtUtc,
        String filePath,
        String payloadJson) {

    public static StoredEventResponse from(StoredEvent event, ObjectMapper objectMapper) throws IOException {
        JsonNode payload = objectMapper.readTree(event.payloadJson());
        if (payload == null || !payload.isObject()) {
            throw new IOException("Stored event payload is not a JSON object");
        }
        JsonNode redacted = PublicJsonSanitizer.redactSampleData(payload);
        return new StoredEventResponse(event.id(), event.agentId(), event.batchId(), event.eventIndex(),
                event.eventType(), event.occurredAtUtc(), event.receivedAtUtc(), event.filePath(),
                objectMapper.writeValueAsString(redacted));
    }
}
