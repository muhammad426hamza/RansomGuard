package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Safe simulation engine: it reports input metadata and never performs detection. */
public final class MockDetectionEngine implements DetectionEngine {
    private final ObjectMapper objectMapper;

    public MockDetectionEngine(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public AnalysisResult analyze(AnalysisRequest request) {
        ObjectNode output = objectMapper.createObjectNode();
        output.put("classification", "SYNTHETIC_SIMULATION");
        output.put("inputEventCount", request.events().size());
        output.put("message", "Mock worker completed a synthetic task; no ransomware detection was performed.");
        return new AnalysisResult(1, "SIMULATED", "mock", false, true, output);
    }
}
