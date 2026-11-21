package com.ransomguard.event;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Parses the supported wire contracts and converts them to a single internal representation. */
public final class EventValidator {
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final int MAX_MESSAGE_BYTES = 1_048_576;
    public static final int MAX_BATCH_EVENTS = 500;
    private static final int MAX_AGENT_ID_LENGTH = 128;
    private static final int MAX_BATCH_ID_LENGTH = 128;
    private static final int MAX_FILE_PATH_LENGTH = 4_096;

    private final ObjectMapper objectMapper;

    public EventValidator() {
        JsonFactory factory = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(50)
                        .maxStringLength(MAX_MESSAGE_BYTES)
                        .maxNumberLength(1_000)
                        .build())
                .build();
        this.objectMapper = new ObjectMapper(factory)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    }

    public EndpointMessage validate(String rawMessage) throws EventValidationException {
        if (rawMessage == null || rawMessage.isBlank()) {
            throw new EventValidationException("Message must not be empty");
        }
        if (rawMessage.getBytes(StandardCharsets.UTF_8).length > MAX_MESSAGE_BYTES) {
            throw new EventValidationException("Message exceeds the maximum size of " + MAX_MESSAGE_BYTES + " bytes");
        }

        final JsonNode root;
        try {
            root = objectMapper.readTree(rawMessage);
        } catch (Exception exception) {
            throw new EventValidationException("Message is not valid JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw new EventValidationException("Message must be a JSON object");
        }

        if (root.has("schemaVersion") || root.has("messageType") || root.has("events")) {
            return validateBatch(root);
        }
        return validateLegacyMessage(root);
    }

    private EndpointMessage validateBatch(JsonNode root) throws EventValidationException {
        JsonNode schemaVersion = root.get("schemaVersion");
        if (schemaVersion == null || !schemaVersion.isIntegralNumber()
                || schemaVersion.intValue() != CURRENT_SCHEMA_VERSION) {
            throw new EventValidationException("schemaVersion must be " + CURRENT_SCHEMA_VERSION);
        }
        if (!"EVENT_BATCH".equals(text(root.get("messageType")))) {
            throw new EventValidationException("messageType must be EVENT_BATCH");
        }

        String agentId = requiredText(root, "agentId", MAX_AGENT_ID_LENGTH);
        String batchId = requiredText(root, "batchId", MAX_BATCH_ID_LENGTH);
        Instant generatedAt = requiredInstant(root, "generatedAt");
        JsonNode eventNodes = root.get("events");
        if (eventNodes == null || !eventNodes.isArray()) {
            throw new EventValidationException("events must be an array");
        }
        if (eventNodes.size() > MAX_BATCH_EVENTS) {
            throw new EventValidationException("events must contain at most " + MAX_BATCH_EVENTS + " items");
        }

        List<EndpointEvent> events = new ArrayList<>(eventNodes.size());
        for (int index = 0; index < eventNodes.size(); index++) {
            JsonNode eventNode = eventNodes.get(index);
            if (!eventNode.isObject()) {
                throw new EventValidationException("events[" + index + "] must be a JSON object");
            }
            String typeName = requiredText(eventNode, "eventType", 64);
            EventType eventType = parseEventType(typeName);
            Instant occurredAt = eventNode.has("occurredAt")
                    ? requiredInstant(eventNode, "occurredAt")
                    : generatedAt;
            String filePath = optionalText(eventNode, "filePath", MAX_FILE_PATH_LENGTH);
            events.add(new EndpointEvent(eventType, occurredAt, eventNode.get("filePath") == null
                    ? null : filePath, eventNode.toString()));
        }

        return new EndpointMessage(CURRENT_SCHEMA_VERSION, agentId, batchId, generatedAt, false, events);
    }

    private EndpointMessage validateLegacyMessage(JsonNode root) throws EventValidationException {
        String agentId = requiredText(root, "agentId", MAX_AGENT_ID_LENGTH);
        String eventName = requiredText(root, "event", 64);
        EventType eventType = parseEventType(eventName);
        Instant receivedAt = Instant.now();
        String filePath = optionalText(root, "filePath", MAX_FILE_PATH_LENGTH);
        EndpointEvent event = new EndpointEvent(eventType, receivedAt,
                root.has("filePath") ? filePath : null, root.toString());
        return new EndpointMessage(CURRENT_SCHEMA_VERSION, agentId,
                "legacy-" + UUID.randomUUID(), receivedAt, true, List.of(event));
    }

    private EventType parseEventType(String value) throws EventValidationException {
        try {
            return EventType.fromWireValue(value);
        } catch (IllegalArgumentException exception) {
            throw new EventValidationException(exception.getMessage(), exception);
        }
    }

    private String requiredText(JsonNode object, String field, int maxLength) throws EventValidationException {
        String value = text(object.get(field));
        if (value == null || value.isBlank()) {
            throw new EventValidationException(field + " is required and must be a string");
        }
        if (value.length() > maxLength) {
            throw new EventValidationException(field + " exceeds " + maxLength + " characters");
        }
        return value;
    }

    private String optionalText(JsonNode object, String field, int maxLength) throws EventValidationException {
        JsonNode node = object.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        String value = text(node);
        if (value == null) {
            throw new EventValidationException(field + " must be a string when provided");
        }
        if (value.length() > maxLength) {
            throw new EventValidationException(field + " exceeds " + maxLength + " characters");
        }
        return value;
    }

    private Instant requiredInstant(JsonNode object, String field) throws EventValidationException {
        String value = requiredText(object, field, 64);
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw new EventValidationException(field + " must be an ISO-8601 UTC timestamp", exception);
        }
    }

    private String text(JsonNode node) {
        return node != null && node.isTextual() ? node.textValue() : null;
    }
}
