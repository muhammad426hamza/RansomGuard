package com.ransomguard.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.event.EndpointEvent;
import com.ransomguard.event.EndpointMessage;

import java.sql.SQLException;
import java.sql.Connection;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/** Coordinates event-to-task creation and the task lifecycle exposed to workers. */
public final class AnalysisTaskService {
    private final AnalysisTaskRepository taskRepository;
    private final ResultCollector resultCollector;
    private final ObjectMapper objectMapper;
    private final int maxAttempts;
    private final Clock clock;

    public AnalysisTaskService(AnalysisTaskRepository taskRepository, ResultCollector resultCollector,
                               ObjectMapper objectMapper, int maxAttempts) {
        this(taskRepository, resultCollector, objectMapper, maxAttempts, Clock.systemUTC());
    }

    AnalysisTaskService(AnalysisTaskRepository taskRepository, ResultCollector resultCollector,
                        ObjectMapper objectMapper, int maxAttempts, Clock clock) {
        if (maxAttempts < 1 || maxAttempts > 20) {
            throw new IllegalArgumentException("Task max attempts must be between 1 and 20");
        }
        this.taskRepository = taskRepository;
        this.resultCollector = resultCollector;
        this.objectMapper = objectMapper;
        this.maxAttempts = maxAttempts;
        this.clock = clock;
    }

    /** Creates one durable task for an analysis-bearing batch; unique source keys make retries idempotent. */
    public void persistForBatch(Connection connection, EndpointMessage message, String analysisSessionId)
            throws SQLException {
        if (message.legacy() || message.events().stream().noneMatch(this::requiresAnalysis)) {
            return;
        }
        String taskId = "task-" + UUID.randomUUID();
        List<AnalysisInputEvent> events = message.events().stream()
                .map(event -> new AnalysisInputEvent(event.eventType().name(), event.occurredAt().toString(),
                        event.filePath(), event.payloadJson()))
                .toList();
        AnalysisRequest request = new AnalysisRequest(1, "ANALYSIS_REQUEST", taskId,
                message.agentId(), message.batchId(), events);
        taskRepository.createForBatch(connection, taskId, message.agentId(), message.batchId(),
                serialize(request), maxAttempts, clock.instant(), analysisSessionId);
    }

    public Optional<AnalysisTaskRecord> find(String taskId) throws SQLException {
        return taskRepository.findById(taskId);
    }

    public List<AnalysisTaskRecord> list(String statusValue, int limit, int offset) throws SQLException {
        return list(sessionRepositoryActiveId(), statusValue, limit, offset);
    }

    public List<AnalysisTaskRecord> list(String sessionId, String statusValue, int limit, int offset)
            throws SQLException {
        AnalysisTaskStatus status = null;
        if (statusValue != null && !statusValue.isBlank()) {
            try {
                status = AnalysisTaskStatus.valueOf(statusValue.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("status must be PENDING, ASSIGNED, RUNNING, COMPLETED, or FAILED");
            }
        }
        return taskRepository.findRecent(sessionId, status, limit, offset);
    }

    public long count() throws SQLException {
        return taskRepository.count();
    }

    public long count(String sessionId) throws SQLException {
        return taskRepository.countByStatus(sessionId, null);
    }

    public long count(AnalysisTaskStatus status) throws SQLException {
        return taskRepository.countByStatus(status);
    }

    public long count(String sessionId, AnalysisTaskStatus status) throws SQLException {
        return taskRepository.countByStatus(sessionId, status);
    }

    public Optional<AnalysisTaskRecord> claimNext(String workerId) throws SQLException {
        return taskRepository.claimNext(workerId, clock.instant());
    }

    public AnalysisTaskRecord markRunning(String taskId, String workerId)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        return taskRepository.markRunning(taskId, workerId, clock.instant());
    }

    public AnalysisTaskResult collectResult(String taskId, String workerId, TaskResultRequest request)
            throws SQLException {
        return resultCollector.collect(taskId, workerId, request);
    }

    public AnalysisTaskRecord fail(String taskId, String workerId, TaskFailureRequest request)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        String message = request == null || request.message() == null ? "Worker reported task failure"
                : request.message().trim();
        if (message.isBlank()) {
            message = "Worker reported task failure";
        }
        message = message.replaceAll("[\\p{Cntrl}]", " ");
        if (message.length() > 500) {
            message = message.substring(0, 500);
        }
        return taskRepository.failTask(taskId, workerId, message, clock.instant());
    }

    public List<AnalysisTaskAttemptRecord> attempts(String taskId) throws SQLException {
        return taskRepository.findAttempts(taskId);
    }

    public Optional<AnalysisTaskResult> result(String taskId) throws SQLException {
        return taskRepository.findResult(taskId);
    }

    public List<AnalysisTaskResult> recentResults(int limit, int offset) throws SQLException {
        return taskRepository.findRecentResults(limit, offset);
    }

    public List<AnalysisTaskResult> recentResults(String sessionId, int limit, int offset) throws SQLException {
        return taskRepository.findRecentResults(sessionId, limit, offset);
    }

    public long countResults() throws SQLException {
        return taskRepository.countResults();
    }

    public long countResults(String sessionId) throws SQLException {
        return taskRepository.countResults(sessionId);
    }

    public int expireInactiveWorkers(Instant cutoff, Instant now) throws SQLException {
        return taskRepository.expireInactiveWorkers(cutoff, now);
    }

    public long averageProcessingDurationMillis() throws SQLException {
        return taskRepository.averageProcessingDurationMillis();
    }

    public long averageProcessingDurationMillis(String sessionId) throws SQLException {
        return taskRepository.averageProcessingDurationMillis(sessionId);
    }

    public String activeSessionId() throws SQLException {
        return taskRepository.activeSessionId();
    }

    private String sessionRepositoryActiveId() throws SQLException {
        return taskRepository.activeSessionId();
    }

    private boolean requiresAnalysis(EndpointEvent event) {
        return switch (event.eventType()) {
            case FILE_CREATED, FILE_MODIFIED, FILE_RENAMED, FILE_DELETED, SUSPICIOUS_ACTIVITY -> true;
            default -> false;
        };
    }

    private String serialize(AnalysisRequest request) {
        try {
            return objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Validated event batch could not be serialized as an analysis task", exception);
        }
    }
}
