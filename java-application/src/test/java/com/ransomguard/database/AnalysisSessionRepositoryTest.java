package com.ransomguard.database;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskRecord;
import com.ransomguard.analysis.AnalysisTaskRepository;
import com.ransomguard.analysis.AnalysisTaskResult;
import com.ransomguard.analysis.AnalysisTaskStatus;
import com.ransomguard.analysis.SystemStatisticsRepository;
import com.ransomguard.analysis.TaskNotFoundException;
import com.ransomguard.event.EndpointMessage;
import com.ransomguard.event.EventValidator;
import com.ransomguard.worker.WorkerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalysisSessionRepositoryTest {
    @TempDir
    Path temporaryDirectory;

    private DatabaseManager databaseManager;
    private AnalysisSessionRepository sessions;
    private EventRepository events;
    private AnalysisTaskRepository tasks;
    private AlertRepository alerts;
    private EndpointRepository endpoints;
    private WorkerRepository workers;
    private SystemStatisticsRepository statistics;
    private final EventValidator validator = new EventValidator();

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(temporaryDirectory.resolve("analysis-sessions.db"));
        sessions = new AnalysisSessionRepository(databaseManager);
        endpoints = new EndpointRepository(databaseManager);
        events = new EventRepository(databaseManager, endpoints, sessions);
        tasks = new AnalysisTaskRepository(databaseManager, sessions);
        alerts = new AlertRepository(databaseManager, sessions);
        workers = new WorkerRepository(databaseManager, new ObjectMapper());
        statistics = new SystemStatisticsRepository(databaseManager);
    }

    @Test
    void resetPreservesHistoryAndRegistrationsAndAcceptsNewAnalysis() throws Exception {
        String oldSession = sessions.activeSessionId();
        String oldTaskId = persistBatchWithTask("before-reset");
        String workerId = registerWorker("reset-worker");
        AnalysisTaskResult oldResult = completeTask(oldTaskId, workerId);
        alerts.save("PC-RESET", null, "LOW", 0.1, "fixture alert retained as historical evidence",
                Instant.now(), "{}");

        AnalysisSessionTransition firstReset = sessions.reset();
        String firstNewSession = firstReset.activeSession().sessionId();
        assertNotEquals(oldSession, firstNewSession);
        assertEquals(oldSession, firstReset.previousSession().sessionId());
        assertEquals(1, events.count(oldSession));
        assertEquals(1, alerts.count(oldSession));
        assertEquals(1, tasks.countByStatus(oldSession, null));
        assertEquals(1, tasks.countResults(oldSession));
        assertEquals(0, events.count(firstNewSession));
        assertEquals(0, alerts.count(firstNewSession));
        assertEquals(0, tasks.countByStatus(firstNewSession, null));
        assertEquals(0, tasks.countResults(firstNewSession));
        assertEquals(1, endpoints.count(), "endpoint registration survives a session transition");
        assertEquals(1, workers.count(), "worker registration and heartbeat state survive a session transition");
        assertEquals(1, statistics.read().totalWorkers());
        assertEquals(0, statistics.read().totalEvents());
        assertEquals(0, statistics.read().completedTasks());
        assertEquals(0.0, statistics.read().averageTaskProcessingMillis());

        assertThrows(TaskNotFoundException.class, () -> tasks.submitResult(oldTaskId, workerId,
                oldResult.resultJson(), oldResult.synthetic(), oldResult.processingDurationMillis(), Instant.now()),
                "a delayed duplicate result from the closed session cannot enter the current session");

        String newTaskId = persistBatchWithTask("after-reset");
        AnalysisTaskResult newResult = completeTask(newTaskId, workerId);
        assertEquals(1, events.count());
        assertEquals(1, tasks.countByStatus(AnalysisTaskStatus.COMPLETED));
        assertEquals(1, tasks.countResults());
        assertEquals(newTaskId, tasks.findRecentResults(1, 0).getFirst().taskId());
        assertEquals(1, endpoints.count());
        assertEquals(1, workers.count());

        AnalysisSessionTransition secondReset = sessions.reset();
        assertNotEquals(firstNewSession, secondReset.activeSession().sessionId());
        assertEquals(1, events.count(firstNewSession));
        assertEquals(1, tasks.countResults(firstNewSession));
        assertEquals(newTaskId, newResult.taskId());
        assertEquals(0, events.count());
        assertEquals(0, tasks.countResults());
        assertEquals(1, endpoints.count());
        assertEquals(1, workers.count());
        assertEquals(3, scalarCount("SELECT COUNT(*) FROM analysis_sessions"));
    }

    @Test
    void resetRejectsPendingAssignedAndRunningWorkAndRollsBackSessionChange() throws Exception {
        for (AnalysisTaskStatus state : List.of(AnalysisTaskStatus.PENDING,
                AnalysisTaskStatus.ASSIGNED, AnalysisTaskStatus.RUNNING)) {
            Fixture fixture = new Fixture(temporaryDirectory.resolve(state.name() + ".db"));
            String workerId = fixture.registerWorker("worker-" + state.name());
            String taskId = fixture.persistBatchWithTask("batch-" + state.name());
            if (state == AnalysisTaskStatus.ASSIGNED || state == AnalysisTaskStatus.RUNNING) {
                fixture.tasks.claimNext(workerId, Instant.now()).orElseThrow();
            }
            if (state == AnalysisTaskStatus.RUNNING) {
                fixture.tasks.markRunning(taskId, workerId, Instant.now());
            }
            String previousSession = fixture.sessions.activeSessionId();
            ActiveAnalysisTasksException error = assertThrows(ActiveAnalysisTasksException.class,
                    fixture.sessions::reset, "reset must reject " + state + " analysis work");
            assertTrue(error.getMessage().contains(state.name().toLowerCase()));
            assertEquals(previousSession, fixture.sessions.activeSessionId(),
                    "the session pointer remains unchanged after a rejected reset");
            fixture.close();
        }
    }

    @Test
    void concurrentEventSubmissionAndResetKeepEventAndTaskInOneSession() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicReference<String> submittedSession = new AtomicReference<>();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> submission = pool.submit(() -> {
                ready.countDown();
                start.await();
                EndpointMessage message = message("concurrent-batch");
                events.persist(message, (connection, validated, sessionId) -> {
                    submittedSession.set(sessionId);
                    tasks.createForBatch(connection, "task-concurrent", validated.agentId(), validated.batchId(),
                            "{}", 3, Instant.now(), sessionId);
                });
                return null;
            });
            Future<Boolean> reset = pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    sessions.reset();
                    return true;
                } catch (ActiveAnalysisTasksException conflict) {
                    return false;
                }
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            submission.get(10, TimeUnit.SECONDS);
            reset.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }

        String activeSession = sessions.activeSessionId();
        assertEquals(activeSession, submittedSession.get());
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT COUNT(*) FROM events e
                     JOIN event_batches b ON b.agent_id = e.agent_id AND b.batch_id = e.batch_id
                     JOIN analysis_tasks t ON t.source_agent_id = e.agent_id AND t.source_batch_id = e.batch_id
                     WHERE e.analysis_session_id = ? AND b.analysis_session_id = ? AND t.analysis_session_id = ?
                     """)) {
            statement.setString(1, activeSession);
            statement.setString(2, activeSession);
            statement.setString(3, activeSession);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1), "atomic submit/reset ordering keeps related rows in one session");
            }
        }
    }

    private String persistBatchWithTask(String batchId) throws Exception {
        String taskId = "task-" + UUID.randomUUID();
        EndpointMessage message = message(batchId);
        events.persist(message, (connection, validated, sessionId) -> tasks.createForBatch(connection,
                taskId, validated.agentId(), validated.batchId(), "{}", 3, Instant.now(), sessionId));
        return taskId;
    }

    private EndpointMessage message(String batchId) throws Exception {
        return validator.validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-RESET",
                 "batchId":"%s","generatedAt":"2026-12-08T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED","filePath":"C:/safe-test/%s.txt"}]}
                """.formatted(batchId, batchId));
    }

    private String registerWorker(String workerId) throws SQLException {
        workers.register(workerId, workerId, List.of("cpu"), Instant.now());
        return workerId;
    }

    private AnalysisTaskResult completeTask(String taskId, String workerId) throws Exception {
        tasks.claimNext(workerId, Instant.now()).orElseThrow();
        tasks.markRunning(taskId, workerId, Instant.now());
        return tasks.submitResult(taskId, workerId, "{\"analysisMode\":\"TEST\",\"synthetic\":false}",
                false, 17, Instant.now());
    }

    private long scalarCount(String sql) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private final class Fixture {
        private final DatabaseManager fixtureDatabase;
        private final AnalysisSessionRepository sessions;
        private final EndpointRepository endpoints;
        private final EventRepository events;
        private final AnalysisTaskRepository tasks;
        private final WorkerRepository workers;
        private final EventValidator validator = new EventValidator();

        private Fixture(Path path) throws Exception {
            fixtureDatabase = new DatabaseManager(path);
            sessions = new AnalysisSessionRepository(fixtureDatabase);
            endpoints = new EndpointRepository(fixtureDatabase);
            events = new EventRepository(fixtureDatabase, endpoints, sessions);
            tasks = new AnalysisTaskRepository(fixtureDatabase, sessions);
            workers = new WorkerRepository(fixtureDatabase, new ObjectMapper());
        }

        private String persistBatchWithTask(String batchId) throws Exception {
            String taskId = "task-" + UUID.randomUUID();
            EndpointMessage message = validator.validate("""
                    {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-RESET",
                     "batchId":"%s","generatedAt":"2026-12-08T12:00:00Z",
                     "events":[{"eventType":"FILE_MODIFIED","filePath":"C:/safe-test/%s.txt"}]}
                    """.formatted(batchId, batchId));
            events.persist(message, (connection, validated, sessionId) -> tasks.createForBatch(connection,
                    taskId, validated.agentId(), validated.batchId(), "{}", 3, Instant.now(), sessionId));
            return taskId;
        }

        private String registerWorker(String workerId) throws SQLException {
            workers.register(workerId, workerId, List.of("cpu"), Instant.now());
            return workerId;
        }

        private void close() throws SQLException {
            try (Connection connection = fixtureDatabase.openConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "UPDATE analysis_tasks SET status='FAILED' WHERE status IN ('PENDING','ASSIGNED','RUNNING')")) {
                statement.executeUpdate();
            }
        }
    }
}
