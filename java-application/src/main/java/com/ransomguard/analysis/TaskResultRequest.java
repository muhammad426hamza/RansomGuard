package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.JsonNode;

public record TaskResultRequest(JsonNode result, boolean synthetic, long processingDurationMillis) {
}
