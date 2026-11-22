package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.JsonNode;

public record AnalysisResult(
        int schemaVersion,
        String analysisMode,
        String engine,
        boolean detectionPerformed,
        boolean synthetic,
        JsonNode output) {
}
