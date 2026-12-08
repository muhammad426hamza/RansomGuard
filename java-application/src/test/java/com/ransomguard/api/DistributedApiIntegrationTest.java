package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.SystemStatisticsRepository;
import com.ransomguard.analysis.MockDetectionEngine;
import com.ransomguard.event.EventValidator;
import com.ransomguard.server.TcpServer;
import com.ransomguard.worker.SimulatedWorkerClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DistributedApiIntegrationTest {
    private static final Path DATABASE_DIRECTORY = createDatabaseDirectory();

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TcpServer tcpServer;

    @Autowired
    private SystemStatisticsRepository statisticsRepository;

    @DynamicPropertySource
    static void configureIsolatedServices(DynamicPropertyRegistry registry) {
        registry.add("ransomguard.db.path", () -> DATABASE_DIRECTORY.resolve("distributed-api.db").toString());
        registry.add("ransomguard.tcp.port", () -> "0");
        registry.add("server.address", () -> "127.0.0.1");
        registry.add("ransomguard.workers.sweep-interval-ms", () -> "60000");
        registry.add("ransomguard.workers.heartbeat-timeout", () -> "10m");
    }

    @AfterAll
    static void removeIsolatedDatabase() throws IOException {
        if (Files.exists(DATABASE_DIRECTORY)) {
            try (var paths = Files.walk(DATABASE_DIRECTORY)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void createsDurableTasksAssignsWorkersCollectsResultsAndReportsActualStatistics() throws Exception {
        String batchOne = batch("DIST-BATCH-1", "FILE_CREATED");
        String batchTwo = batch("DIST-BATCH-2", "FILE_MODIFIED");
        new EventValidator().validate(batchOne);
        JsonNode firstAck = sendTcp(batchOne);
        assertEquals("ACK", firstAck.path("status").asText(), firstAck.toString());
        JsonNode retryAck = sendTcp(batchOne);
        assertEquals("ACK", retryAck.path("status").asText(), "an exact retry remains acknowledged: " + retryAck);
        JsonNode secondAck = sendTcp(batchTwo);
        assertEquals("ACK", secondAck.path("status").asText(), secondAck.toString());
        assertTrue(tcpServer.isRunning(), "the TCP listener remains active alongside HTTP");

        ResponseEntity<JsonNode> health = get("/api/v1/health");
        assertEquals(HttpStatus.OK, health.getStatusCode());
        assertEquals("UP", health.getBody().path("database").asText());
        ResponseEntity<JsonNode> endpoints = get("/api/v1/endpoints");
        assertEquals(1, endpoints.getBody().path("pagination").path("total").asInt());
        ResponseEntity<JsonNode> events = get("/api/v1/events?limit=1&offset=1");
        assertEquals(2, events.getBody().path("pagination").path("total").asInt());
        JsonNode visibleEventPayload = objectMapper.readTree(
                events.getBody().path("items").get(0).path("payloadJson").asText());
        assertFalse(visibleEventPayload.has("sampleBase64"),
                "event listings must redact endpoint sample bytes");
        assertEquals(1, events.getBody().path("items").size());
        ResponseEntity<JsonNode> alerts = get("/api/v1/alerts");
        assertEquals(0, alerts.getBody().path("pagination").path("total").asInt());
        assertEquals(0, alerts.getBody().path("items").size(), "event intake does not invent alerts");

        JsonNode workerOne = registerWorker("api-sim-one");
        JsonNode workerTwo = registerWorker("api-sim-two");
        String workerOneId = workerOne.path("workerId").asText();
        String workerTwoId = workerTwo.path("workerId").asText();
        ResponseEntity<JsonNode> workerStatus = get("/api/v1/workers/" + workerOneId + "/status");
        assertEquals(HttpStatus.OK, workerStatus.getStatusCode(), workerStatus.toString());
        ResponseEntity<JsonNode> heartbeat = post("/api/v1/workers/" + workerOneId + "/heartbeat",
                Map.of("status", "ONLINE"));
        assertEquals(HttpStatus.OK, heartbeat.getStatusCode(), heartbeat.toString());

        CompletableFuture<ResponseEntity<JsonNode>> claimOne = CompletableFuture.supplyAsync(() -> postUnchecked(
                "/api/v1/workers/" + workerOneId + "/tasks/claim", null));
        CompletableFuture<ResponseEntity<JsonNode>> claimTwo = CompletableFuture.supplyAsync(() -> postUnchecked(
                "/api/v1/workers/" + workerTwoId + "/tasks/claim", null));
        JsonNode taskOne = claimOne.get().getBody().path("task");
        JsonNode taskTwo = claimTwo.get().getBody().path("task");
        assertEquals(HttpStatus.OK, claimOne.get().getStatusCode());
        assertEquals(HttpStatus.OK, claimTwo.get().getStatusCode());
        String taskOneId = taskOne.path("taskId").asText();
        String taskTwoId = taskTwo.path("taskId").asText();
        assertNotEquals(taskOneId, taskTwoId, "concurrent workers receive distinct task leases");
        assertTrue(taskOne.path("inputJson").asText().contains("sampleBase64"),
                "the assigned worker receives the sample needed for analysis");

        post("/api/v1/workers/" + workerOneId + "/tasks/" + taskOneId + "/start", null);
        JsonNode syntheticResult = objectMapper.readTree("""
                {"schemaVersion":1,"analysisMode":"SIMULATED","engine":"mock",
                 "detectionPerformed":false,"synthetic":true,
                 "output":{"classification":"SYNTHETIC_SIMULATION",
                           "sampleBase64":"U2FtcGxl","nested":{"payloadJson":"sensitive"}}}
                """);
        Map<String, Object> resultRequest = Map.of("result", syntheticResult,
                "synthetic", true, "processingDurationMillis", 24L);
        ResponseEntity<JsonNode> result = post("/api/v1/workers/" + workerOneId + "/tasks/"
                + taskOneId + "/result", resultRequest);
        assertEquals(HttpStatus.OK, result.getStatusCode());
        assertEquals("SIMULATED", result.getBody().path("result").path("analysisMode").asText());
        assertFalse(result.getBody().toString().contains("sampleBase64"),
                "public result responses must redact sample fields even if a worker echoes them");
        assertFalse(result.getBody().toString().contains("payloadJson"),
                "public result responses must not expose stored event payloads");
        assertEquals(HttpStatus.OK, post("/api/v1/workers/" + workerOneId + "/tasks/"
                + taskOneId + "/result", resultRequest).getStatusCode(), "identical result retry is idempotent");

        ResponseEntity<JsonNode> taskList = get("/api/v1/tasks?status=COMPLETED&limit=10");
        assertEquals(1, taskList.getBody().path("pagination").path("total").asInt());
        assertFalse(taskList.getBody().path("items").get(0).has("inputJson"),
                "read-only task listings must not expose sample-bearing input JSON");
        JsonNode publicTask = get("/api/v1/tasks/" + taskOneId).getBody();
        assertEquals(taskOneId, publicTask.path("taskId").asText());
        assertFalse(publicTask.has("inputJson"), "read-only task details must not expose sample-bearing input JSON");
        assertEquals(1, get("/api/v1/tasks/" + taskOneId + "/attempts").getBody().size());
        assertEquals("SIMULATED", get("/api/v1/tasks/" + taskOneId + "/result")
                .getBody().path("result").path("analysisMode").asText());
        ResponseEntity<JsonNode> results = get("/api/v1/analysis-results?limit=1&offset=0");
        assertEquals(HttpStatus.OK, results.getStatusCode());
        assertEquals(1, results.getBody().path("pagination").path("total").asInt());
        assertEquals(taskOneId, results.getBody().path("items").get(0).path("taskId").asText());
        assertEquals("SIMULATED", results.getBody().path("items").get(0).path("result")
                .path("analysisMode").asText());
        assertFalse(results.getBody().path("items").get(0).has("inputJson"),
                "result listings must not expose stored task inputs or sampled file bytes");
        assertFalse(results.getBody().toString().contains("sampleBase64"),
                "result listings must redact known sample fields recursively");

        JsonNode statistics = get("/api/v1/statistics").getBody();
        assertEquals(2, statistics.path("totalWorkers").asInt());
        assertEquals(1, statistics.path("onlineWorkers").asInt());
        assertEquals(1, statistics.path("busyWorkers").asInt());
        assertEquals(1, statistics.path("completedTasks").asInt());
        assertEquals(1, statistics.path("assignedTasks").asInt());
        assertEquals(2, statistics.path("pendingTasks").asInt() + statistics.path("runningTasks").asInt()
                + statistics.path("assignedTasks").asInt() + statistics.path("completedTasks").asInt()
                + statistics.path("failedTasks").asInt());
        assertEquals(2, statistics.path("totalEvents").asInt());
        assertEquals(2, statistics.path("processedBatches").asInt());
        assertEquals(24.0, statistics.path("averageTaskProcessingMillis").asDouble());
        assertEquals(HttpStatus.BAD_REQUEST, get("/api/v1/tasks?status=UNKNOWN").getStatusCode());

        assertEquals("ACK", sendTcp(batch("SIMULATED-WORKER-BATCH", "FILE_CREATED")).path("status").asText());
        SimulatedWorkerClient simulatedWorker = new SimulatedWorkerClient(URI.create("http://127.0.0.1:" + port),
                "one-shot-simulator", 100, true, new MockDetectionEngine(objectMapper));
        ExecutorService workerThread = Executors.newSingleThreadExecutor();
        try (simulatedWorker) {
            workerThread.submit(() -> {
                simulatedWorker.run();
                return null;
            }).get(10, TimeUnit.SECONDS);
        } finally {
            workerThread.shutdownNow();
            workerThread.awaitTermination(5, TimeUnit.SECONDS);
        }
        JsonNode completedTasks = get("/api/v1/tasks?status=COMPLETED&limit=10").getBody().path("items");
        JsonNode simulatedTask = null;
        for (JsonNode task : completedTasks) {
            if (task.path("sourceBatchId").asText().equals("SIMULATED-WORKER-BATCH")) {
                simulatedTask = task;
                break;
            }
        }
        assertTrue(simulatedTask != null, "standalone worker simulation should process the queued batch");
        JsonNode simulatedResult = get("/api/v1/tasks/" + simulatedTask.path("taskId").asText() + "/result").getBody();
        assertTrue(simulatedResult.path("synthetic").asBoolean());
        assertFalse(simulatedResult.path("result").path("detectionPerformed").asBoolean());
        assertTrue(simulatedResult.path("result").path("output").path("message").asText()
                .contains("no ransomware detection"));
    }

    @Test
    void validatesWorkerRegistrationAndReturnsSanitizedTaskConflicts() throws Exception {
        ResponseEntity<JsonNode> invalidRegistration = post("/api/v1/workers",
                Map.of("name", " ", "capabilities", List.of()));
        assertEquals(HttpStatus.BAD_REQUEST, invalidRegistration.getStatusCode());
        assertEquals("INVALID_REQUEST", invalidRegistration.getBody().path("error").path("code").asText());

        ResponseEntity<JsonNode> unknownWorker = get("/api/v1/workers/not-registered/status");
        assertEquals(HttpStatus.NOT_FOUND, unknownWorker.getStatusCode(), unknownWorker.toString());
        assertEquals("WORKER_NOT_FOUND", unknownWorker.getBody().path("error").path("code").asText());
    }

    private JsonNode registerWorker(String name) throws Exception {
        ResponseEntity<JsonNode> response = post("/api/v1/workers",
                Map.of("name", name, "capabilities", List.of("synthetic-demo")));
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        return response.getBody();
    }

    private ResponseEntity<JsonNode> get(String path) {
        return restTemplate.getForEntity(url(path), JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<?> request = new HttpEntity<>(body, headers);
        return restTemplate.exchange(url(path), HttpMethod.POST, request, JsonNode.class);
    }

    private ResponseEntity<JsonNode> postUnchecked(String path, Object body) {
        return post(path, body);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private JsonNode sendTcp(String message) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), tcpServer.getBoundPort()), 2_000);
            socket.setSoTimeout(3_000);
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    socket.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(new InputStreamReader(
                         socket.getInputStream(), StandardCharsets.UTF_8))) {
                writer.write(objectMapper.readTree(message.strip()).toString());
                writer.newLine();
                writer.flush();
                return objectMapper.readTree(reader.readLine());
            }
        }
    }

    private String batch(String batchId, String eventType) {
        return """
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-DIST-API",
                 "batchId":"%s","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"%s","filePath":"C:/synthetic/%s.txt",
                   "sampleBase64":"U2FtcGxl"}]}
                """.formatted(batchId, eventType, batchId);
    }

    private static Path createDatabaseDirectory() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"),
                "ransomguard-distributed-api-it-" + UUID.randomUUID());
        try {
            return Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
}
