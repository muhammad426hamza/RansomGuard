package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DetectionEngineTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AnalysisRequest request = new AnalysisRequest(1, "ANALYSIS_REQUEST", "task-test",
            "PC-TEST", "BATCH-TEST", List.of());

    @Test
    void mockEngineLabelsItsResultAsSyntheticAndDoesNotClaimDetection() {
        AnalysisResult result = new MockDetectionEngine(objectMapper).analyze(request);

        assertEquals("SIMULATED", result.analysisMode());
        assertTrue(result.synthetic());
        assertFalse(result.detectionPerformed());
        assertTrue(result.output().path("message").asText().contains("no ransomware detection"));
    }

    @Test
    void jsonProcessAdapterCapturesOutputAndErrorWithBoundedExecution() throws Exception {
        try (JsonLineProcessAdapter adapter = adapter("echo", Duration.ofSeconds(3), 256)) {
            ProcessExecutionResult output = adapter.execute("{\"hello\":\"world\"}");
            assertEquals(0, output.exitCode());
            assertEquals("{\"hello\":\"world\"}", output.standardOutput());
            assertTrue(output.standardError().isEmpty());
        }

        try (JsonLineProcessAdapter adapter = adapter("fail", Duration.ofSeconds(3), 256)) {
            ProcessExecutionResult output = adapter.execute("{}");
            assertEquals(7, output.exitCode());
            assertTrue(output.standardError().contains("synthetic stderr fixture"));
        }
    }

    @Test
    void processAdapterEnforcesOutputAndTimeoutLimits() {
        try (JsonLineProcessAdapter adapter = adapter("flood", Duration.ofSeconds(3), 64)) {
            assertThrows(DetectionEngineException.class, () -> adapter.execute("{}"));
        }
        try (JsonLineProcessAdapter adapter = adapter("sleep", Duration.ofMillis(250), 256)) {
            assertThrows(DetectionEngineException.class, () -> adapter.execute("{}"));
        }
    }

    @Test
    void externalEngineValidatesItsJsonResponseContract() throws Exception {
        try (ExternalProcessDetectionEngine engine = new ExternalProcessDetectionEngine(
                fixtureCommand("native-result"), Duration.ofSeconds(3), 1, objectMapper)) {
            AnalysisResult result = engine.analyze(request);
            assertEquals("NATIVE", result.analysisMode());
            assertEquals("fixture", result.engine());
            assertFalse(result.synthetic());
            assertTrue(result.output().path("fixture").asBoolean());
        }
    }

    private JsonLineProcessAdapter adapter(String mode, Duration timeout, int maxOutputBytes) {
        return new JsonLineProcessAdapter(fixtureCommand(mode), timeout, 1, maxOutputBytes);
    }

    private List<String> fixtureCommand(String mode) {
        String javaName = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", javaName).toString();
        return List.of(javaExecutable, "-cp", System.getProperty("java.class.path"),
                JsonProcessFixture.class.getName(), mode);
    }
}
