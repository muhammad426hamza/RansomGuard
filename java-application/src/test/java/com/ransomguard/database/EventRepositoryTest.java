package com.ransomguard.database;

import com.ransomguard.event.EndpointMessage;
import com.ransomguard.event.EventValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventRepositoryTest {
    @TempDir
    Path temporaryDirectory;

    private DatabaseManager databaseManager;
    private EndpointRepository endpointRepository;
    private EventRepository eventRepository;

    @BeforeEach
    void setUp() throws Exception {
        databaseManager = new DatabaseManager(temporaryDirectory.resolve("ransomguard.db"));
        endpointRepository = new EndpointRepository(databaseManager);
        eventRepository = new EventRepository(databaseManager, endpointRepository);
    }

    @Test
    void persistsEventBatchAndMakesRetriesIdempotent() throws Exception {
        EndpointMessage message = new EventValidator().validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"BATCH-1","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[
                   {"eventType":"FILE_MODIFIED","filePath":"C:/data/it's-safe.txt","size":12},
                   {"eventType":"SUSPICIOUS_ACTIVITY","occurredAt":"2026-11-21T12:01:00Z","score":0.8}
                 ]}
                """);

        assertEquals(2, eventRepository.persist(message));
        assertEquals(0, eventRepository.persist(message));
        assertEquals(2, eventRepository.count());
        assertEquals(1, endpointRepository.findAll(20, 0).size());
        assertEquals("PC-01", endpointRepository.findAll(20, 0).getFirst().agentId());
        StoredEvent fileEvent = eventRepository.findRecent(10, 0).stream()
                .filter(event -> event.filePath() != null)
                .findFirst()
                .orElseThrow();
        assertEquals("it's-safe.txt", fileEvent.filePath().substring(8));
    }

    @Test
    void rollsBackEndpointAndEarlierEventsIfAnyBatchInsertFails() throws Exception {
        EndpointMessage message = new EventValidator().validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-02",
                 "batchId":"BATCH-FAIL","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED"},{"eventType":"FILE_DELETED"}]}
                """);
        try (Connection connection = databaseManager.openConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER fail_second_event BEFORE INSERT ON events
                    WHEN NEW.event_index = 1
                    BEGIN SELECT RAISE(ABORT, 'test failure'); END
                    """);
        }

        assertThrows(SQLException.class, () -> eventRepository.persist(message));
        assertEquals(0, eventRepository.count());
        assertEquals(0, endpointRepository.findAll(20, 0).size());
    }

    @Test
    void storesAlertsUsingPreparedValuesAndReturnsThemByPage() throws Exception {
        EndpointMessage hello = new EventValidator().validate(
                "{\"agentId\":\"PC-03\",\"event\":\"ENDPOINT_CONNECTED\"}");
        eventRepository.persist(hello);
        StoredEvent event = eventRepository.findRecent(1, 0).getFirst();
        AlertRepository alertRepository = new AlertRepository(databaseManager);

        long alertId = alertRepository.save("PC-03", event.id(), "HIGH", 0.91,
                "Suspicious file activity: user's documents", Instant.parse("2026-11-21T12:02:00Z"),
                "{\"indicator\":\"rapid-renames\"}");

        StoredAlert alert = alertRepository.findRecent(10, 0).getFirst();
        assertEquals(alertId, alert.id());
        assertEquals("Suspicious file activity: user's documents", alert.summary());
        assertEquals(0.91, alert.riskScore());
    }

    @Test
    void rejectsReuseOfBatchIdWithDifferentContents() throws Exception {
        EventValidator validator = new EventValidator();
        EndpointMessage first = validator.validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-04",
                 "batchId":"REUSED-ID","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED","filePath":"C:/one.txt"}]}
                """);
        EndpointMessage changed = validator.validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-04",
                 "batchId":"REUSED-ID","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_DELETED","filePath":"C:/one.txt"}]}
                """);
        eventRepository.persist(first);

        assertThrows(SQLException.class, () -> eventRepository.persist(changed));
        assertEquals(1, eventRepository.count());
    }

    @Test
    void concurrentRetriesOfOneBatchPersistOnlyOneCopy() throws Exception {
        EndpointMessage message = new EventValidator().validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-CONCURRENT",
                 "batchId":"CONCURRENT-BATCH","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED"},{"eventType":"FILE_MODIFIED"}]}
                """);
        int submissions = 12;
        ExecutorService executor = Executors.newFixedThreadPool(6);
        CountDownLatch ready = new CountDownLatch(6);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try {
            for (int index = 0; index < submissions; index++) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent test did not start in time");
                    }
                    return eventRepository.persist(message);
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS), "all concurrent workers should be ready");
            start.countDown();
            for (Future<Integer> result : results) {
                result.get(10, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertEquals(2, eventRepository.count());
        assertEquals(1, endpointRepository.findAll(10, 0).size());
    }
}
