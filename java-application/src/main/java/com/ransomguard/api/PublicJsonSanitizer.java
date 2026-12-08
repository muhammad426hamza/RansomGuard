package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Set;

/** Removes stored task/sample fields before JSON reaches read-only HTTP responses. */
final class PublicJsonSanitizer {
    private static final Set<String> SENSITIVE_FIELDS = Set.of("sampleBase64", "inputJson", "payloadJson");

    private PublicJsonSanitizer() {
    }

    static JsonNode redactSampleData(JsonNode value) {
        if (value == null) {
            return null;
        }
        if (value.isObject()) {
            ObjectNode redacted = ((ObjectNode) value).deepCopy();
            Iterator<String> fields = redacted.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (SENSITIVE_FIELDS.contains(field)) {
                    fields.remove();
                } else {
                    redacted.set(field, redactSampleData(redacted.get(field)));
                }
            }
            return redacted;
        }
        if (value.isArray()) {
            ArrayNode redacted = ((ArrayNode) value).deepCopy();
            for (int index = 0; index < redacted.size(); index++) {
                redacted.set(index, redactSampleData(redacted.get(index)));
            }
            return redacted;
        }
        return value.deepCopy();
    }
}
