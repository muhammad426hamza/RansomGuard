package com.ransomguard.worker;

import com.ransomguard.analysis.AnalysisTaskRepository;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** Persistent, thread-safe worker registry backed by SQLite. */
public final class WorkerRegistry {
    private final WorkerRepository workerRepository;
    private final AnalysisTaskRepository taskRepository;
    private final Duration heartbeatTimeout;
    private final Clock clock;

    public WorkerRegistry(WorkerRepository workerRepository, AnalysisTaskRepository taskRepository,
                          Duration heartbeatTimeout) {
        this(workerRepository, taskRepository, heartbeatTimeout, Clock.systemUTC());
    }

    WorkerRegistry(WorkerRepository workerRepository, AnalysisTaskRepository taskRepository,
                   Duration heartbeatTimeout, Clock clock) {
        if (heartbeatTimeout == null || heartbeatTimeout.isZero() || heartbeatTimeout.isNegative()) {
            throw new IllegalArgumentException("Heartbeat timeout must be positive");
        }
        this.workerRepository = workerRepository;
        this.taskRepository = taskRepository;
        this.heartbeatTimeout = heartbeatTimeout;
        this.clock = clock;
    }

    public WorkerRecord register(WorkerRegistrationRequest request) throws SQLException {
        if (request == null) {
            throw new IllegalArgumentException("Worker registration body is required");
        }
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isBlank() || name.length() > 80 || name.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("name must contain 1 to 80 printable characters");
        }
        List<String> capabilities = request.capabilities() == null ? List.of() : request.capabilities().stream()
                .map(value -> value == null ? "" : value.trim())
                .toList();
        if (capabilities.size() > 32 || capabilities.stream()
                .anyMatch(value -> value.isBlank() || value.length() > 64
                        || value.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("capabilities must contain at most 32 non-empty values of 64 characters");
        }
        if (capabilities.stream().distinct().count() != capabilities.size()) {
            throw new IllegalArgumentException("capabilities must not contain duplicates");
        }
        String workerId = "worker-" + UUID.randomUUID();
        Instant now = clock.instant();
        return workerRepository.register(workerId, name, capabilities, now);
    }

    public Optional<WorkerRecord> find(String workerId) throws SQLException {
        return workerRepository.findById(workerId);
    }

    public List<WorkerRecord> list(int limit, int offset) throws SQLException {
        return workerRepository.findAll(limit, offset);
    }

    public long count() throws SQLException {
        return workerRepository.count();
    }

    public long count(WorkerStatus status) throws SQLException {
        return workerRepository.countByStatus(status);
    }

    public WorkerRecord heartbeat(String workerId, String statusValue) throws SQLException {
        final WorkerStatus requestedStatus;
        try {
            requestedStatus = WorkerStatus.valueOf(statusValue == null ? ""
                    : statusValue.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("status must be ONLINE, BUSY, or ERROR");
        }
        if (requestedStatus == WorkerStatus.OFFLINE) {
            throw new IllegalArgumentException("OFFLINE is assigned by the master after heartbeat timeout");
        }
        Instant now = clock.instant();
        if (requestedStatus == WorkerStatus.ERROR) {
            if (!taskRepository.markWorkerErrorAndReleaseTasks(workerId, now, "Worker reported an error")) {
                return null;
            }
            return workerRepository.findById(workerId).orElse(null);
        }
        WorkerRecord worker = workerRepository.heartbeat(workerId, requestedStatus, now);
        if (worker == null) {
            return null;
        }
        return worker;
    }

    public WorkerRecord markOffline(String workerId) throws SQLException {
        Instant now = clock.instant();
        if (!taskRepository.markWorkerOfflineAndReleaseTasks(workerId, now, "Worker shut down cleanly")) {
            return null;
        }
        return workerRepository.findById(workerId).orElse(null);
    }

    /** Expires stale workers and releases their current task leases in the same database transaction. */
    public int expireInactiveWorkers() throws SQLException {
        Instant now = clock.instant();
        return taskRepository.expireInactiveWorkers(now.minus(heartbeatTimeout), now);
    }
}
