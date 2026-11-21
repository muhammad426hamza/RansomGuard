package com.ransomguard.event;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventValidatorTest {
    private final EventValidator validator = new EventValidator();

    @Test
    void acceptsExistingLegacyEndpointHello() throws Exception {
        EndpointMessage message = validator.validate(
                "{\"agentId\":\"PC-01\",\"event\":\"ENDPOINT_CONNECTED\"}");

        assertTrue(message.legacy());
        assertEquals("PC-01", message.agentId());
        assertEquals(EventType.ENDPOINT_CONNECTED, message.events().getFirst().eventType());
        assertNotNull(message.events().getFirst().occurredAt());
    }

    @Test
    void acceptsVersionedBatchAndDefaultsEventTimeToGeneratedAt() throws Exception {
        EndpointMessage message = validator.validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"BATCH-001","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_MODIFIED","filePath":"C:/safe/test.txt","entropy":7.1}]}
                """);

        assertEquals("BATCH-001", message.batchId());
        assertEquals(EventType.FILE_MODIFIED, message.events().getFirst().eventType());
        assertEquals("2026-11-21T12:00:00Z", message.events().getFirst().occurredAt().toString());
        assertTrue(message.events().getFirst().payloadJson().contains("entropy"));
    }

    @Test
    void rejectsUnknownEventTypesAndUnsupportedSchemaVersions() {
        assertThrows(EventValidationException.class, () -> validator.validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"B-1","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"UNKNOWN"}]}
                """));
        assertThrows(EventValidationException.class, () -> validator.validate("""
                {"schemaVersion":2,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"B-1","generatedAt":"2026-11-21T12:00:00Z","events":[]}
                """));
    }

    @Test
    void rejectsDuplicateKeysMalformedJsonAndOversizedMessages() {
        assertThrows(EventValidationException.class,
                () -> validator.validate("{\"agentId\":\"A\",\"agentId\":\"B\",\"event\":\"ENDPOINT_CONNECTED\"}"));
        assertThrows(EventValidationException.class,
                () -> validator.validate("{\"agentId\":\"A\",\"event\":\"ENDPOINT_CONNECTED\"} {}"));
        assertThrows(EventValidationException.class, () -> validator.validate("not-json"));
        assertThrows(EventValidationException.class,
                () -> validator.validate(" ".repeat(EventValidator.MAX_MESSAGE_BYTES + 1)));
    }
}
