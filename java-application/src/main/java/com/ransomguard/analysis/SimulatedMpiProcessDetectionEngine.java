
package com.ransomguard.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;

/**
 * Runs the OpenMPI entropy prototype.
 * This engine performs synthetic calculations only.
 */
public final class SimulatedMpiProcessDetectionEngine
        implements DetectionEngine, AutoCloseable {

    private final JsonLineProcessAdapter processAdapter;
    private final ObjectMapper objectMapper;

    public SimulatedMpiProcessDetectionEngine(
            List<String> command,
            Duration timeout,
            int maxConcurrentProcesses,
            ObjectMapper objectMapper) {

        this.processAdapter = new JsonLineProcessAdapter(
                command,
                timeout,
                maxConcurrentProcesses,
                JsonLineProcessAdapter.DEFAULT_MAX_OUTPUT_BYTES
        );

        this.objectMapper = objectMapper;
    }

    @Override
    public AnalysisResult analyze(AnalysisRequest request)
            throws DetectionEngineException {

        final String requestJson;

        try {
            requestJson = objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException exception) {
            throw new DetectionEngineException(
                    "Could not encode MPI analysis request", exception);
        }

        ProcessExecutionResult execution =
                processAdapter.execute(requestJson);

        if (execution.exitCode() != 0) {
            throw new DetectionEngineException(
                    "MPI process exited with code " + execution.exitCode());
        }

        if (execution.standardOutput().isBlank()
                || execution.standardOutput().contains("\n")
                || execution.standardOutput().contains("\r")) {
            throw new DetectionEngineException(
                    "MPI process must return one JSON line");
        }

        try {
            JsonNode node = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(execution.standardOutput());

            return validateResult(node);

        } catch (java.io.IOException exception) {
            throw new DetectionEngineException(
                    "MPI process returned invalid JSON", exception);
        }
    }

    private AnalysisResult validateResult(JsonNode node)
            throws DetectionEngineException {

        if (node == null
                || !node.isObject()
                || node.path("schemaVersion").asInt(-1) != 1
                || !"SIMULATED".equals(
                        node.path("analysisMode").asText(""))
                || !"mpi-entropy".equals(
                        node.path("engine").asText(""))
                || !node.path("detectionPerformed").isBoolean()
                || node.path("detectionPerformed").asBoolean()
                || !node.path("synthetic").isBoolean()
                || !node.path("synthetic").asBoolean()
                || !node.path("output").isObject()) {

            throw new DetectionEngineException(
                    "MPI result does not match the simulated result contract");
        }

        return new AnalysisResult(
                1,
                "SIMULATED",
                "mpi-entropy",
                false,
                true,
                node.path("output")
        );
    }

    @Override
    public void close() {
        processAdapter.close();
    }
}
