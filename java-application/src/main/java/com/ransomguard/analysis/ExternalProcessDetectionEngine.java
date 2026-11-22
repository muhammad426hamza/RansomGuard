package com.ransomguard.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

/** Adapter for a coordinated external detection executable using one JSON line per request/result. */
public final class ExternalProcessDetectionEngine implements DetectionEngine, AutoCloseable {
    private final JsonLineProcessAdapter processAdapter;
    private final ObjectMapper objectMapper;

    public ExternalProcessDetectionEngine(List<String> command, Duration timeout, int maxConcurrentProcesses,
                                          ObjectMapper objectMapper) {
        this.processAdapter = new JsonLineProcessAdapter(command, timeout, maxConcurrentProcesses,
                JsonLineProcessAdapter.DEFAULT_MAX_OUTPUT_BYTES);
        this.objectMapper = objectMapper;
    }

    @Override
    public AnalysisResult analyze(AnalysisRequest request) throws DetectionEngineException {
        final String requestJson;
        try {
            requestJson = objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException exception) {
            throw new DetectionEngineException("Could not encode the analysis request", exception);
        }
        ProcessExecutionResult execution = processAdapter.execute(requestJson);
        if (execution.exitCode() != 0) {
            throw new DetectionEngineException("External analysis executable exited with code "
                    + execution.exitCode());
        }
        if (execution.standardOutput().isBlank() || execution.standardOutput().indexOf('\n') >= 0
                || execution.standardOutput().indexOf('\r') >= 0) {
            throw new DetectionEngineException("External analysis must return one JSON line");
        }
        try {
            JsonNode output = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(execution.standardOutput());
            return validateResult(output);
        } catch (java.io.IOException exception) {
            throw new DetectionEngineException("External analysis returned invalid JSON", exception);
        }
    }

    @Override
    public void close() {
        processAdapter.close();
    }

    private AnalysisResult validateResult(JsonNode node) throws DetectionEngineException {
        if (node == null || !node.isObject() || node.path("schemaVersion").asInt(-1) != 1
                || !node.path("analysisMode").asText("").equals("NATIVE")
                || node.path("engine").asText("").isBlank()
                || !node.path("detectionPerformed").isBoolean()
                || !node.path("synthetic").isBoolean() || node.path("synthetic").asBoolean()
                || !node.path("output").isContainerNode()) {
            throw new DetectionEngineException("External analysis result does not match the version 1 result contract");
        }
        return new AnalysisResult(1, "NATIVE", node.path("engine").asText(),
                node.path("detectionPerformed").asBoolean(), false, node.path("output"));
    }
}
