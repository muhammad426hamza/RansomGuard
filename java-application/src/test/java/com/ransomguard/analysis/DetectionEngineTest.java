package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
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
    void openMpiAdapterSupportsLauncherPrefixesAndEnforcesItsTimeout() throws Exception {
        String javaName = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", javaName).toString();
        String fixtureClasses = Path.of(JsonProcessFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()).toString();
        List<String> launcherArguments = List.of("-cp", fixtureClasses,
                JsonProcessFixture.class.getName(), "sleep");
        try (OpenMpiProcessAdapter adapter = new OpenMpiProcessAdapter(
                javaExecutable, launcherArguments, 2, "unused-worker",
                Duration.ofMillis(250), objectMapper)) {
            assertThrows(DetectionEngineException.class, () -> adapter.analyze(request));
        }
    }

    @Test
    void microsoftMpiAdapterUsesWindowsRankSyntaxAndRequestsCudaRanks() throws Exception {
        String javaName = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", javaName).toString();
        String fixtureClasses = Path.of(JsonProcessFixture.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI()).toString();
        List<String> launcherArguments = List.of("-cp", fixtureClasses,
                JsonProcessFixture.class.getName(), "inspect-mpi-args");
        try (MicrosoftMpiProcessAdapter adapter = new MicrosoftMpiProcessAdapter(
                javaExecutable, launcherArguments, 2, 1, "unused-worker.exe",
                Duration.ofSeconds(3), objectMapper)) {
            AnalysisResult result = adapter.analyze(request);
            assertTrue(result.output().path("microsoftRankFlag").asBoolean());
            assertTrue(result.output().path("cudaFlag").asBoolean());
        }
    }

    @Test
    void microsoftMpiAdapterRejectsMoreGpuRanksThanMpiRanks() {
        assertThrows(IllegalArgumentException.class, () -> new MicrosoftMpiProcessAdapter(
                "mpiexec.exe", List.of(), 2, 3, "worker.exe", Duration.ofSeconds(3), objectMapper));
    }

    @Test
    void microsoftMpiCudaProcessesEndpointSampleWhenConfigured() throws Exception {
        String launcher = System.getenv("RANSOMGUARD_MSMPI_TEST_LAUNCHER");
        String executable = System.getenv("RANSOMGUARD_MSMPI_TEST_EXECUTABLE");
        Assumptions.assumeTrue(launcher != null && !launcher.isBlank()
                        && executable != null && !executable.isBlank()
                        && "1".equals(System.getenv("RANSOMGUARD_MSMPI_TEST_GPU")),
                "Set the Microsoft MPI test launcher, worker, and GPU flag to run the native hybrid test");
        List<String> launcherArguments = DetectionEngineFactory.parseCommandTokens(
                System.getenv().getOrDefault("RANSOMGUARD_MSMPI_TEST_LAUNCHER_ARGS_JSON", "[]"), true);
        int ranks = Integer.parseInt(System.getenv().getOrDefault("RANSOMGUARD_MSMPI_TEST_RANKS", "2"));
        int gpuRanks = Integer.parseInt(System.getenv().getOrDefault("RANSOMGUARD_MSMPI_TEST_GPU_RANKS", "1"));
        String encodedSample = Base64.getEncoder().encodeToString(
                "safe Windows CUDA integration sample".getBytes(StandardCharsets.UTF_8));
        AnalysisInputEvent event = new AnalysisInputEvent("FILE_MODIFIED", "2026-12-08T00:00:00Z",
                "safe/test.txt", "{\"sampleBase64\":\"" + encodedSample
                + "\",\"baselineEntropy\":0.0}");
        AnalysisRequest nativeRequest = new AnalysisRequest(1, "ANALYSIS_REQUEST", "task-msmpi-cuda-test",
                "PC-TEST", "BATCH-TEST", List.of(event));
        try (MicrosoftMpiProcessAdapter adapter = new MicrosoftMpiProcessAdapter(
                launcher, launcherArguments, ranks, gpuRanks, executable, Duration.ofSeconds(60), objectMapper)) {
            AnalysisResult result = adapter.analyze(nativeRequest);
            assertEquals("NATIVE", result.analysisMode());
            assertEquals("ransomguard-mpi-c-api-v1", result.engine());
            assertFalse(result.synthetic());
            assertTrue(result.detectionPerformed());
            assertEquals("MPI_CUDA", result.output().path("execution").path("backend").asText());
            assertTrue(result.output().path("execution").path("kernelMillis").asDouble() >= 0.0);
            assertEquals("CUDA", result.output().path("execution").path("rankWork").get(0)
                    .path("backend").asText());
        }
    }

    @Test
    void openMpiAdapterAnalyzesEndpointSampleWhenIntegrationWorkerIsConfigured() throws Exception {
        String launcher = System.getenv("RANSOMGUARD_MPI_TEST_LAUNCHER");
        String executable = System.getenv("RANSOMGUARD_MPI_TEST_EXECUTABLE");
        Assumptions.assumeTrue(launcher != null && !launcher.isBlank()
                        && executable != null && !executable.isBlank(),
                "Set RANSOMGUARD_MPI_TEST_LAUNCHER and RANSOMGUARD_MPI_TEST_EXECUTABLE to run the MPI integration test");
        List<String> launcherArguments = DetectionEngineFactory.parseCommandTokens(
                System.getenv().getOrDefault("RANSOMGUARD_MPI_TEST_LAUNCHER_ARGS_JSON", "[]"), true);
        int ranks = Integer.parseInt(System.getenv().getOrDefault("RANSOMGUARD_MPI_TEST_RANKS", "2"));
        String encodedSample = Base64.getEncoder().encodeToString(
                "safe endpoint sample bytes".getBytes(StandardCharsets.UTF_8));
        AnalysisInputEvent event = new AnalysisInputEvent("FILE_MODIFIED", "2026-12-02T00:00:00Z",
                "safe/test.txt", "{\"sampleBase64\":\"" + encodedSample
                + "\",\"baselineEntropy\":0.0}");
        AnalysisRequest nativeRequest = new AnalysisRequest(1, "ANALYSIS_REQUEST", "task-mpi-integration",
                "PC-TEST", "BATCH-TEST", List.of(event));
        try (OpenMpiProcessAdapter adapter = new OpenMpiProcessAdapter(
                launcher, launcherArguments, ranks, executable, Duration.ofSeconds(30), objectMapper)) {
            AnalysisResult result = adapter.analyze(nativeRequest);
            assertEquals("NATIVE", result.analysisMode());
            assertEquals("ransomguard-mpi-c-api-v1", result.engine());
            assertFalse(result.synthetic());
            assertTrue(result.detectionPerformed());
            assertEquals("MPI_CPU", result.output().path("execution").path("backend").asText());
            assertEquals(1, result.output().path("activity").path("sampleCount").asInt());
            assertEquals(ranks, result.output().path("execution").path("rankWork").size());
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

    @Test
    void processCommandConfigurationPreservesArgumentBoundariesWithoutShellParsing() {
        assertEquals(List.of("wsl.exe", "-d", "Ubuntu-24.04", "--",
                        "/repository/native worker/rg_json_worker"),
                DetectionEngineFactory.parseCommandTokens(
                        "[\"wsl.exe\",\"-d\",\"Ubuntu-24.04\",\"--\","
                                + "\"/repository/native worker/rg_json_worker\"]",
                        false));
        assertEquals(List.of(), DetectionEngineFactory.parseCommandTokens("[]", true));
        assertThrows(IllegalArgumentException.class,
                () -> DetectionEngineFactory.parseCommandTokens("[]", false));
        assertThrows(IllegalArgumentException.class,
                () -> DetectionEngineFactory.parseCommandTokens("{\"command\":\"worker\"}", false));
        assertThrows(IllegalArgumentException.class,
                () -> DetectionEngineFactory.parseCommandTokens("[\"worker\",\"bad\\narg\"]", false));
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
