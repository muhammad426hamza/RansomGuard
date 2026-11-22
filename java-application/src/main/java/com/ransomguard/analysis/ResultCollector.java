package com.ransomguard.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;

/** Validates task output and persists one idempotent result per completed task. */
public final class ResultCollector {
    private static final int MAX_RESULT_BYTES = 64 * 1024;
    private static final long MAX_PROCESSING_MILLIS = 86_400_000L;
    private final AnalysisTaskRepository taskRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ResultCollector(AnalysisTaskRepository taskRepository, ObjectMapper objectMapper) {
        this(taskRepository, objectMapper, Clock.systemUTC());
    }

    ResultCollector(AnalysisTaskRepository taskRepository, ObjectMapper objectMapper, Clock clock) {
        this.taskRepository = taskRepository;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public AnalysisTaskResult collect(String taskId, String workerId, TaskResultRequest request)
            throws SQLException {
        if (request == null || request.result() == null || !request.result().isObject()) {
            throw new IllegalArgumentException("result must be a JSON object");
        }
        if (request.processingDurationMillis() < 0
                || request.processingDurationMillis() > MAX_PROCESSING_MILLIS) {
            throw new IllegalArgumentException("processingDurationMillis must be between 0 and 86400000");
        }
        JsonNode result = request.result();
        if (result.path("schemaVersion").asInt(-1) != 1) {
            throw new IllegalArgumentException("result schemaVersion must be 1");
        }
        String mode = result.path("analysisMode").asText("");
        if (!mode.equals("SIMULATED") && !mode.equals("NATIVE")) {
            throw new IllegalArgumentException("analysisMode must be SIMULATED or NATIVE");
        }
        String engine = result.path("engine").asText("").trim();
        JsonNode output = result.path("output");
        if (engine.isBlank() || engine.length() > 128 || !result.path("detectionPerformed").isBoolean()
                || !result.path("synthetic").isBoolean() || !output.isContainerNode()) {
            throw new IllegalArgumentException("result must include engine, synthetic, detectionPerformed, and structured output fields");
        }
        if (result.path("synthetic").asBoolean() != request.synthetic()) {
            throw new IllegalArgumentException("synthetic result field must match the request metadata");
        }
        if (mode.equals("SIMULATED") && (!request.synthetic() || result.path("detectionPerformed").asBoolean())) {
            throw new IllegalArgumentException("simulated results must be synthetic and must not claim detection");
        }
        if (mode.equals("NATIVE") && request.synthetic()) {
            throw new IllegalArgumentException("native results must not be labelled synthetic");
        }

        String resultJson = serialize(result);
        if (resultJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_RESULT_BYTES) {
            throw new IllegalArgumentException("result exceeds the 65536-byte limit");
        }
        return taskRepository.submitResult(taskId, workerId, resultJson, request.synthetic(),
                request.processingDurationMillis(), clock.instant());
    }

    private String serialize(JsonNode result) {
        try {
            return objectMapper.writeValueAsString(result);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("result JSON could not be encoded", exception);
        }
    }
}
