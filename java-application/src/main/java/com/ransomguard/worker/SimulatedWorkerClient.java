package com.ransomguard.worker;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisRequest;
import com.ransomguard.analysis.AnalysisResult;
import com.ransomguard.analysis.DetectionEngine;
import com.ransomguard.analysis.DetectionEngineFactory;
import com.ransomguard.analysis.DetectionEngineException;
import com.ransomguard.analysis.MockDetectionEngine;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Local task-polling worker; its configured detection engine determines whether results are synthetic. */
public final class SimulatedWorkerClient implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(SimulatedWorkerClient.class.getName());
    private final URI baseUri;
    private final String workerName;
    private final long pollIntervalMillis;
    private final boolean once;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3)).build();
    private final DetectionEngine detectionEngine;
    private final ScheduledExecutorService heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "ransomguard-simulated-worker-heartbeat");
        thread.setDaemon(true);
        return thread;
    });
    private volatile String workerId;
    private volatile boolean closed;

    public SimulatedWorkerClient(URI baseUri, String workerName, long pollIntervalMillis, boolean once) {
        this(baseUri, workerName, pollIntervalMillis, once, null);
    }

    public SimulatedWorkerClient(URI baseUri, String workerName, long pollIntervalMillis, boolean once,
                                 DetectionEngine detectionEngine) {
        if (baseUri == null || !(baseUri.getScheme().equals("http") || baseUri.getScheme().equals("https"))) {
            throw new IllegalArgumentException("Master URL must use HTTP or HTTPS");
        }
        if (pollIntervalMillis < 100 || pollIntervalMillis > 60_000) {
            throw new IllegalArgumentException("Poll interval must be between 100 and 60000 milliseconds");
        }
        this.baseUri = URI.create(baseUri.toString().replaceAll("/+$", ""));
        this.workerName = workerName;
        this.pollIntervalMillis = pollIntervalMillis;
        this.once = once;
        this.detectionEngine = detectionEngine == null ? new MockDetectionEngine(objectMapper) : detectionEngine;
    }

    public static void main(String[] args) throws Exception {
        URI baseUri = URI.create(args.length > 0 ? args[0] : "http://127.0.0.1:8080");
        String name = args.length > 1 ? args[1] : "ransomguard-simulated-worker";
        long pollMillis = args.length > 2 ? Long.parseLong(args[2]) : 1_000;
        boolean once = args.length > 3 && args[3].equalsIgnoreCase("--once");
        DetectionEngine engine = DetectionEngineFactory.fromSystemConfiguration(new ObjectMapper());
        SimulatedWorkerClient client = new SimulatedWorkerClient(baseUri, name, pollMillis, once, engine);
        Runtime.getRuntime().addShutdownHook(new Thread(client::close, "ransomguard-worker-shutdown"));
        try (client) {
            client.run();
        } finally {
            if (engine instanceof AutoCloseable closeable) {
                closeable.close();
            }
        }
    }

    public void run() throws IOException, InterruptedException, DetectionEngineException {
        JsonNode registration = post("/api/v1/workers", Map.of("name", workerName, "capabilities", List.of("analysis-task")));
        workerId = registration.path("workerId").asText();
        if (workerId.isBlank()) {
            throw new IOException("Master did not return a worker ID");
        }
        LOGGER.info(() -> "Registered analysis worker " + workerId + " at " + baseUri);
        long heartbeatMillis = Math.max(500, pollIntervalMillis * 2);
        heartbeatExecutor.scheduleAtFixedRate(() -> sendHeartbeat(), heartbeatMillis,
                heartbeatMillis, TimeUnit.MILLISECONDS);

        do {
            JsonNode claim = post("/api/v1/workers/" + workerId + "/tasks/claim", null);
            if (!claim.path("status").asText().equals("ASSIGNED") || claim.path("task").isMissingNode()
                    || claim.path("task").isNull()) {
                if (once) {
                    break;
                }
                Thread.sleep(pollIntervalMillis);
                continue;
            }
            processTask(claim.path("task"));
            if (once) {
                break;
            }
        } while (!closed);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        heartbeatExecutor.shutdownNow();
        if (workerId != null) {
            try {
                post("/api/v1/workers/" + workerId + "/shutdown", null);
            } catch (Exception exception) {
                LOGGER.log(Level.FINE, "Could not mark simulated worker offline", exception);
            }
        }
    }

    private void processTask(JsonNode taskNode) throws IOException, InterruptedException {
        String taskId = taskNode.path("taskId").asText();
        if (taskId.isBlank()) {
            throw new IOException("Master returned a task without a task ID");
        }
        post("/api/v1/workers/" + workerId + "/tasks/" + taskId + "/start", null);
        AnalysisRequest request = objectMapper.readValue(taskNode.path("inputJson").asText(), AnalysisRequest.class);
        long started = System.nanoTime();
        try {
            AnalysisResult result = detectionEngine.analyze(request);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            post("/api/v1/workers/" + workerId + "/tasks/" + taskId + "/result",
                    Map.of("result", objectMapper.valueToTree(result),
                            "synthetic", result.synthetic(), "processingDurationMillis", elapsedMillis));
            LOGGER.info(() -> "Completed analysis task " + taskId + " in " + elapsedMillis + " ms");
        } catch (DetectionEngineException exception) {
            LOGGER.log(Level.WARNING, "Configured analysis engine could not process task " + taskId, exception);
            post("/api/v1/workers/" + workerId + "/tasks/" + taskId + "/failure",
                    Map.of("message", "Configured analysis engine failed"));
        }
    }

    private void sendHeartbeat() {
        try {
            post("/api/v1/workers/" + workerId + "/heartbeat", Map.of("status", "ONLINE"));
        } catch (Exception exception) {
            LOGGER.log(Level.FINE, "Simulated worker heartbeat failed", exception);
        }
    }

    private JsonNode post(String path, Object body) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(baseUri.resolve(path))
                .timeout(Duration.ofSeconds(10));
        if (body == null) {
            request.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        }
        HttpResponse<String> response = httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Master API returned HTTP " + response.statusCode());
        }
        if (response.body().isBlank()) {
            return objectMapper.createObjectNode();
        }
        return objectMapper.readTree(response.body());
    }
}
