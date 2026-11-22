package com.ransomguard.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskRepository;
import com.ransomguard.database.DatabaseManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class WorkerRegistryTest {
    private static final Instant INITIAL_TIME = Instant.parse("2026-11-21T12:00:00Z");

    @TempDir
    Path temporaryDirectory;

    private MutableClock clock;
    private WorkerRegistry registry;
    private WorkerRepository repository;

    @BeforeEach
    void setUp() throws Exception {
        DatabaseManager databaseManager = new DatabaseManager(temporaryDirectory.resolve("workers.db"));
        ObjectMapper objectMapper = new ObjectMapper();
        repository = new WorkerRepository(databaseManager, objectMapper);
        registry = new WorkerRegistry(repository, new AnalysisTaskRepository(databaseManager),
                Duration.ofSeconds(10), clock = new MutableClock(INITIAL_TIME));
    }

    @Test
    void tracksUniqueWorkersHeartbeatStatesTimeoutAndRecovery() throws Exception {
        WorkerRecord first = registry.register(new WorkerRegistrationRequest("simulation", List.of("cpu")));
        WorkerRecord second = registry.register(new WorkerRegistrationRequest("simulation", List.of("gpu")));
        assertNotEquals(first.workerId(), second.workerId());
        assertEquals(2, registry.count());
        assertEquals(List.of("cpu"), registry.find(first.workerId()).orElseThrow().capabilities());

        assertEquals(WorkerStatus.BUSY, registry.heartbeat(first.workerId(), "BUSY").status());
        assertEquals(WorkerStatus.BUSY, registry.find(first.workerId()).orElseThrow().status());
        assertEquals(0, registry.expireInactiveWorkers(), "active workers should not cause database status writes");
        assertEquals(INITIAL_TIME, registry.find(first.workerId()).orElseThrow().lastHeartbeatAt());

        clock.set(INITIAL_TIME.plusSeconds(11));
        assertEquals(2, registry.expireInactiveWorkers());
        assertEquals(0, registry.expireInactiveWorkers(), "already-offline workers are not rewritten every sweep");
        assertEquals(2, registry.count(WorkerStatus.OFFLINE));

        WorkerRecord recovered = registry.heartbeat(first.workerId(), "ONLINE");
        assertEquals(WorkerStatus.ONLINE, recovered.status());
        assertEquals(INITIAL_TIME.plusSeconds(11), recovered.lastHeartbeatAt());
        assertEquals(WorkerStatus.ERROR, registry.heartbeat(first.workerId(), "ERROR").status());
        assertEquals(WorkerStatus.ONLINE, registry.heartbeat(first.workerId(), "ONLINE").status());
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        private MutableClock(Instant instant) {
            this.instant = instant;
        }

        void set(Instant value) {
            instant = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
