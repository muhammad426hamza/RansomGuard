package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.ransomguard.worker.WorkerStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisTaskFlowTest {
    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DatabaseManager databaseManager;
    private EndpointRepository endpointRepository;
    private EventRepository eventRepository;
    private AnalysisTaskRepository taskRepository;
    private AnalysisTaskService taskService;
    private WorkerRegistry workerRegistry;
    private EventProcessor eventProcessor;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(temporaryDirectory.resolve("distributed.db"));
        endpointRepository = new EndpointRepository(databaseManager);
        eventRepository = new EventRepository(databaseManager, endpointRepository);
        taskRepository = new AnalysisTaskRepository(databaseManager);
        ResultCollector resultCollector = new ResultCollector(taskRepository, objectMapper);
        taskService = new AnalysisTaskService(taskRepository, resultCollector, objectMapper, 2);
        workerRegistry = new WorkerRegistry(new WorkerRepository(databaseManager, objectMapper),
                taskRepository, Duration.ofSeconds(30));
        eventProcessor = new EventProcessor(new EventValidator(),
                new PersistentEventHandler(eventRepository, taskService));
    }

    @Test
    void persistsEventBatchAndCreatesExactlyOneTaskAcrossRetries() throws Exception {
        String batch = fileBatch("BATCH-IDEMPOTENT", "FILE_MODIFIED");
        eventProcessor.process(batch);
        eventProcessor.process(batch);

        assertEquals(1, eventRepository.count());
        assertEquals(1, taskRepository.count());
        AnalysisTaskRecord task = taskRepository.findRecent(null, 10, 0).getFirst();
        assertEquals(AnalysisTaskStatus.PENDING, task.status());
        assertEquals("ANALYSIS_REQUEST", objectMapper.readTree(task.inputJson()).path("messageType").asText());

        eventProcessor.process("{\"agentId\":\"PC-LEGACY\",\"event\":\"ENDPOINT_CONNECTED\"}");
        assertEquals(2, eventRepository.count());
        assertEquals(1, taskRepository.count(), "legacy endpoint hello does not create analysis work");
    }

    @Test
    void concurrentlyRetryingOneBatchCreatesOneEventSetAndOneTask() throws Exception {
        String batch = fileBatch("BATCH-CONCURRENT-TASK", "FILE_MODIFIED");
        ExecutorService executor = Executors.newFixedThreadPool(6);
        List<Future<?>> submissions = new ArrayList<>();
        try {
            for (int index = 0; index < 12; index++) {
                submissions.add(executor.submit(() -> {
                    eventProcessor.process(batch);
                    return null;
                }));
            }
            for (Future<?> submission : submissions) {
                submission.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
        assertEquals(1, eventRepository.count());
        assertEquals(1, taskRepository.count());
    }

    @Test
    void rollsBackEventAndEndpointWhenDurableTaskCreationFails() throws Exception {
        try (var connection = databaseManager.openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER reject_analysis_task BEFORE INSERT ON analysis_tasks
                    BEGIN SELECT RAISE(ABORT, 'synthetic database failure'); END
                    """);
        }
        assertThrows(com.ransomguard.event.EventProcessingException.class,
                () -> eventProcessor.process(fileBatch("BATCH-ROLLBACK-TASK", "FILE_CREATED")));
        assertEquals(0, eventRepository.count());
        assertEquals(0, endpointRepository.count());
        assertEquals(0, taskRepository.count());
    }

    @Test
    void assignsOneTaskPerOnlineWorkerAndCollectsAnIdempotentSyntheticResult() throws Exception {
        eventProcessor.process(fileBatch("BATCH-ONE", "FILE_CREATED"));
        eventProcessor.process(fileBatch("BATCH-TWO", "FILE_RENAMED"));
        WorkerRecord workerOne = register("simulation-one");
        WorkerRecord workerTwo = register("simulation-two");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<AnalysisTaskRecord> first = executor.submit(() -> taskService.claimNext(workerOne.workerId()).orElseThrow());
            Future<AnalysisTaskRecord> second = executor.submit(() -> taskService.claimNext(workerTwo.workerId()).orElseThrow());
            AnalysisTaskRecord firstTask = first.get(5, TimeUnit.SECONDS);
            AnalysisTaskRecord secondTask = second.get(5, TimeUnit.SECONDS);
            assertNotEquals(firstTask.taskId(), secondTask.taskId());
            assertTrue(taskService.claimNext(workerOne.workerId()).isEmpty(), "busy workers cannot claim another task");

            taskService.markRunning(firstTask.taskId(), workerOne.workerId());
            JsonNode synthetic = objectMapper.readTree("""
                    {"schemaVersion":1,"analysisMode":"SIMULATED","engine":"mock",
                     "detectionPerformed":false,"synthetic":true,
                     "output":{"classification":"SYNTHETIC_SIMULATION"}}
                    """);
            TaskResultRequest request = new TaskResultRequest(synthetic, true, 18);
            AnalysisTaskResult result = taskService.collectResult(firstTask.taskId(), workerOne.workerId(), request);
            AnalysisTaskResult retry = taskService.collectResult(firstTask.taskId(), workerOne.workerId(), request);

            assertEquals(result, retry);
            assertEquals(AnalysisTaskStatus.COMPLETED,
                    taskRepository.findById(firstTask.taskId()).orElseThrow().status());
            assertEquals(WorkerStatus.ONLINE, workerRegistry.find(workerOne.workerId()).orElseThrow().status());
            assertEquals("COMPLETED", taskService.attempts(firstTask.taskId()).getFirst().status());
            assertEquals(18, taskRepository.averageProcessingDurationMillis());
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void heartbeatExpiryRequeuesWorkAndRetryLimitPreservesAttemptHistory() throws Exception {
        eventProcessor.process(fileBatch("BATCH-RETRY", "FILE_DELETED"));
        WorkerRecord worker = register("failure-simulation");
        AnalysisTaskRecord firstAttempt = taskService.claimNext(worker.workerId()).orElseThrow();
        taskService.markRunning(firstAttempt.taskId(), worker.workerId());

        Instant now = Instant.now();
        assertEquals(1, taskRepository.expireInactiveWorkers(now.plusSeconds(1), now));
        assertEquals(WorkerStatus.OFFLINE, workerRegistry.find(worker.workerId()).orElseThrow().status());
        assertEquals(AnalysisTaskStatus.PENDING,
                taskRepository.findById(firstAttempt.taskId()).orElseThrow().status());
        assertEquals("REQUEUED", taskService.attempts(firstAttempt.taskId()).getFirst().status());

        workerRegistry.heartbeat(worker.workerId(), "ONLINE");
        AnalysisTaskRecord secondAttempt = taskService.claimNext(worker.workerId()).orElseThrow();
        assertEquals(2, secondAttempt.attempts());
        AnalysisTaskRecord failed = taskService.fail(secondAttempt.taskId(), worker.workerId(),
                new TaskFailureRequest("synthetic worker failure"));
        assertEquals(AnalysisTaskStatus.FAILED, failed.status());
        assertEquals(WorkerStatus.ERROR, workerRegistry.find(worker.workerId()).orElseThrow().status());
        assertEquals(List.of("REQUEUED", "FAILED"), taskService.attempts(firstAttempt.taskId()).stream()
                .map(AnalysisTaskAttemptRecord::status).toList());
        assertEquals(1, taskRepository.countByStatus(AnalysisTaskStatus.FAILED));
    }

    @Test
    void rejectsInvalidWorkerRegistrationsAndWorkerCannotSubmitConflictingResults() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> workerRegistry.register(new WorkerRegistrationRequest("", List.of())));
        assertThrows(IllegalArgumentException.class,
                () -> workerRegistry.register(new WorkerRegistrationRequest("bad", List.of("gpu", "gpu"))));

        eventProcessor.process(fileBatch("BATCH-CONFLICT", "FILE_CREATED"));
        WorkerRecord worker = register("result-conflict");
        AnalysisTaskRecord task = taskService.claimNext(worker.workerId()).orElseThrow();
        JsonNode first = objectMapper.readTree("""
                {"schemaVersion":1,"analysisMode":"SIMULATED","engine":"mock",
                 "detectionPerformed":false,"synthetic":true,"output":{"attempt":1}}
                """);
        taskService.collectResult(task.taskId(), worker.workerId(), new TaskResultRequest(first, true, 5));
        JsonNode changed = objectMapper.readTree("""
                {"schemaVersion":1,"analysisMode":"SIMULATED","engine":"mock",
                 "detectionPerformed":false,"synthetic":true,"output":{"attempt":2}}
                """);
        assertThrows(TaskConflictException.class, () -> taskService.collectResult(task.taskId(), worker.workerId(),
                new TaskResultRequest(changed, true, 5)));
        assertFalse(taskService.result(task.taskId()).orElseThrow().resultJson().contains("attempt\":2"));
    }

    private WorkerRecord register(String name) throws Exception {
        return workerRegistry.register(new WorkerRegistrationRequest(name, List.of("synthetic-demo")));
    }

    private String fileBatch(String batchId, String eventType) {
        return """
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-TASKS",
                 "batchId":"%s","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"%s","filePath":"C:/synthetic/input.txt"}]}
                """.formatted(batchId, eventType);
    }
}
