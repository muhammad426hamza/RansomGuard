package com.ransomguard.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ransomguard.analysis.AnalysisResult;
import com.ransomguard.analysis.AnalysisTaskRecord;
import com.ransomguard.analysis.AnalysisTaskRepository;
import com.ransomguard.analysis.AnalysisTaskService;
import com.ransomguard.analysis.ResultCollector;
import com.ransomguard.analysis.TaskResultRequest;
import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.database.PersistentEventHandler;
import com.ransomguard.event.EventProcessor;
import com.ransomguard.event.EventValidator;
import com.ransomguard.worker.WorkerRecord;
import com.ransomguard.worker.WorkerRegistrationRequest;
import com.ransomguard.worker.WorkerRegistry;
import com.ransomguard.worker.WorkerRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Reproducible synthetic benchmark for Java task queue and SQLite throughput only. */
public final class BackendBenchmark {
    private BackendBenchmark() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseOptions(args);
        int taskCount = integerOption(options, "tasks", 200);
        int parallelWorkers = integerOption(options, "workers", 4);
        int workIterations = integerOption(options, "iterations", 100_000);
        int trials = integerOption(options, "trials", 3);
        if (taskCount < 1 || taskCount > 100_000 || parallelWorkers < 1 || parallelWorkers > 32
                || workIterations < 1 || workIterations > 1_000_000 || trials < 1 || trials > 10) {
            throw new IllegalArgumentException("Use tasks 1..100000, workers 1..32, iterations 1..1000000, and trials 1..10");
        }

        int warmupTasks = Math.min(taskCount, Math.max(8, taskCount / 10));
        runScenario(1, warmupTasks, workIterations);
        if (parallelWorkers > 1) {
            runScenario(parallelWorkers, warmupTasks, workIterations);
        }
        List<ScenarioResult> scenarios = new ArrayList<>();
        for (int trial = 1; trial <= trials; trial++) {
            scenarios.add(withTrial(runScenario(1, taskCount, workIterations), trial));
            if (parallelWorkers > 1) {
                scenarios.add(withTrial(runScenario(parallelWorkers, taskCount, workIterations), trial));
            }
        }
        double baselineAverage = averageElapsed(scenarios, 1);
        double parallelAverage = parallelWorkers == 1 ? baselineAverage : averageElapsed(scenarios, parallelWorkers);
        double speedup = baselineAverage / parallelAverage;
        double efficiency = scenarios.size() == 1 ? 1.0 : speedup / parallelWorkers;
        BenchmarkReport report = new BenchmarkReport(1,
                "Synthetic JSON event batches; no filesystem operations or ransomware detection",
                taskCount, workIterations, warmupTasks, trials, speedup, efficiency, scenarios);
        System.out.println(new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(report));
    }

    private static ScenarioResult withTrial(ScenarioResult result, int trial) {
        return new ScenarioResult(trial, result.workerCount(), result.tasks(), result.elapsedNanos(),
                result.tasksPerSecond(), result.averageProcessingMillis());
    }

    private static double averageElapsed(List<ScenarioResult> scenarios, int workerCount) {
        return scenarios.stream().filter(result -> result.workerCount() == workerCount)
                .mapToLong(ScenarioResult::elapsedNanos).average().orElseThrow();
    }

    static ScenarioResult runScenario(int workerCount, int taskCount, int workIterations) throws Exception {
        Path databaseDirectory = Files.createTempDirectory("ransomguard-benchmark-");
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            DatabaseManager databaseManager = new DatabaseManager(databaseDirectory.resolve("benchmark.db"));
            EndpointRepository endpointRepository = new EndpointRepository(databaseManager);
            EventRepository eventRepository = new EventRepository(databaseManager, endpointRepository);
            AnalysisTaskRepository taskRepository = new AnalysisTaskRepository(databaseManager);
            AnalysisTaskService taskService = new AnalysisTaskService(taskRepository,
                    new ResultCollector(taskRepository, objectMapper), objectMapper, 3);
            EventProcessor eventProcessor = new EventProcessor(new EventValidator(),
                    new PersistentEventHandler(eventRepository, taskService));
            WorkerRegistry workerRegistry = new WorkerRegistry(new WorkerRepository(databaseManager, objectMapper),
                    taskRepository, Duration.ofMinutes(5));

            for (int index = 0; index < taskCount; index++) {
                eventProcessor.process(syntheticBatch(index));
            }
            List<WorkerRecord> workers = new ArrayList<>();
            for (int index = 0; index < workerCount; index++) {
                workers.add(workerRegistry.register(new WorkerRegistrationRequest(
                        "benchmark-worker-" + index, List.of("synthetic-benchmark"))));
            }

            AtomicInteger completed = new AtomicInteger();
            ExecutorService executor = Executors.newFixedThreadPool(workerCount);
            long started = System.nanoTime();
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (WorkerRecord worker : workers) {
                    futures.add(executor.submit(() -> processTasks(worker.workerId(), taskService,
                            objectMapper, workIterations, taskCount, completed)));
                }
                for (Future<?> future : futures) {
                    future.get(10, TimeUnit.MINUTES);
                }
            } finally {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
            long elapsed = System.nanoTime() - started;
            if (completed.get() != taskCount) {
                throw new IllegalStateException("Benchmark completed " + completed.get() + " of " + taskCount + " tasks");
            }
            return new ScenarioResult(0, workerCount, taskCount, elapsed,
                    (double) taskCount * TimeUnit.SECONDS.toNanos(1) / elapsed,
                    taskRepository.averageProcessingDurationMillis());
        } finally {
            deleteTemporaryDirectory(databaseDirectory);
        }
    }

    private static void processTasks(String workerId, AnalysisTaskService taskService, ObjectMapper objectMapper,
                                     int workIterations, int taskCount, AtomicInteger completed) {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                var task = taskService.claimNext(workerId);
                if (task.isEmpty()) {
                    if (completed.get() >= taskCount) {
                        return;
                    }
                    Thread.sleep(1);
                    continue;
                }
                AnalysisTaskRecord assigned = task.get();
                taskService.markRunning(assigned.taskId(), workerId);
                long taskStarted = System.nanoTime();
                String digest = syntheticCpuWork(assigned.inputJson(), workIterations);
                long processingMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - taskStarted);
                ObjectNode output = objectMapper.createObjectNode();
                output.put("classification", "SYNTHETIC_BENCHMARK_ONLY");
                output.put("digest", digest);
                output.put("iterations", workIterations);
                output.put("detectionPerformed", false);
                AnalysisResult result = new AnalysisResult(1, "SIMULATED", "backend-benchmark",
                        false, true, output);
                JsonNode resultJson = objectMapper.valueToTree(result);
                taskService.collectResult(assigned.taskId(), workerId,
                        new TaskResultRequest(resultJson, true, processingMillis));
                completed.incrementAndGet();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception exception) {
                throw new IllegalStateException("Synthetic benchmark task failed", exception);
            }
        }
    }

    private static String syntheticCpuWork(String input, int iterations) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] value = input.getBytes(StandardCharsets.UTF_8);
            for (int index = 0; index < iterations; index++) {
                digest.update(value);
                value = digest.digest();
            }
            return HexFormat.of().formatHex(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String syntheticBatch(int index) {
        return """
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"BENCHMARK-ENDPOINT",
                 "batchId":"BENCH-%06d","generatedAt":"%s",
                 "events":[{"eventType":"FILE_MODIFIED","filePath":"synthetic://input/%06d.txt",
                            "details":{"dataset":"BENIGN_SYNTHETIC"}}]}
                """.formatted(index, Instant.now(), index);
    }

    private static Map<String, String> parseOptions(String[] args) {
        java.util.HashMap<String, String> options = new java.util.HashMap<>();
        for (String argument : args) {
            if (!argument.startsWith("--") || !argument.contains("=")) {
                throw new IllegalArgumentException("Options must use --name=value syntax");
            }
            int equals = argument.indexOf('=');
            options.put(argument.substring(2, equals), argument.substring(equals + 1));
        }
        return options;
    }

    private static int integerOption(Map<String, String> options, String key, int fallback) {
        try {
            return Integer.parseInt(options.getOrDefault(key, Integer.toString(fallback)));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("--" + key + " must be an integer", exception);
        }
    }

    private static void deleteTemporaryDirectory(Path directory) throws IOException {
        if (Files.exists(directory)) {
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    public record BenchmarkReport(int schemaVersion, String dataset, int tasks, int workIterations,
                                  int warmupTasks, int trials,
                                  double speedup, double parallelEfficiency,
                                  List<ScenarioResult> scenarios) {
    }

    public record ScenarioResult(int trial, int workerCount, int tasks, long elapsedNanos,
                                 double tasksPerSecond, double averageProcessingMillis) {
    }
}
