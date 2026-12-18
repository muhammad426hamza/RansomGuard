package com.ransomguard.analysis;

import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.AnalysisSessionRepository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** SQLite-backed task queue, assignment history, and result store. */
public final class AnalysisTaskRepository {
    private static final String TASK_COLUMNS = "task_id, source_agent_id, source_batch_id, input_json, status, "
            + "assigned_worker_id, attempts, max_attempts, created_at_utc, updated_at_utc, started_at_utc, "
            + "completed_at_utc, last_error";
    private final DatabaseManager databaseManager;
    private final AnalysisSessionRepository sessionRepository;

    public AnalysisTaskRepository(DatabaseManager databaseManager) {
        this(databaseManager, new AnalysisSessionRepository(databaseManager));
    }

    public AnalysisTaskRepository(DatabaseManager databaseManager, AnalysisSessionRepository sessionRepository) {
        this.databaseManager = databaseManager;
        this.sessionRepository = sessionRepository;
    }

    public String activeSessionId() throws SQLException {
        return sessionRepository.activeSessionId();
    }

    public AnalysisTaskRecord createForBatch(String taskId, String agentId, String batchId,
                                             String inputJson, int maxAttempts, Instant now) throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                String sessionId = sessionRepository.activeSessionId(connection);
                AnalysisTaskRecord task = createForBatch(connection, taskId, agentId, batchId,
                        inputJson, maxAttempts, now, sessionId);
                connection.commit();
                return task;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    public AnalysisTaskRecord createForBatch(Connection connection, String taskId, String agentId, String batchId,
                                             String inputJson, int maxAttempts, Instant now) throws SQLException {
        sessionRepository.lockActiveSession(connection);
        return createForBatch(connection, taskId, agentId, batchId, inputJson, maxAttempts, now,
                sessionRepository.activeSessionId(connection));
    }

    public AnalysisTaskRecord createForBatch(Connection connection, String taskId, String agentId, String batchId,
                                             String inputJson, int maxAttempts, Instant now,
                                             String analysisSessionId) throws SQLException {
        if (!analysisSessionId.equals(sessionRepository.activeSessionId(connection))) {
            throw new SQLException("Task session does not match the active analysis session");
        }
        String sql = """
                INSERT INTO analysis_tasks(task_id, source_agent_id, source_batch_id, analysis_session_id,
                                           input_json, status,
                                           max_attempts, created_at_utc, updated_at_utc)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)
                ON CONFLICT(source_agent_id, source_batch_id) DO NOTHING
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, taskId);
            statement.setString(2, agentId);
            statement.setString(3, batchId);
            statement.setString(4, analysisSessionId);
            statement.setString(5, inputJson);
            statement.setInt(6, maxAttempts);
            statement.setString(7, now.toString());
            statement.setString(8, now.toString());
            statement.executeUpdate();
        }
        return findBySource(connection, agentId, batchId, analysisSessionId)
                .orElseThrow(() -> new SQLException("Task was not available after insertion"));
    }

    public Optional<AnalysisTaskRecord> findById(String taskId) throws SQLException {
        String sessionId = sessionRepository.activeSessionId();
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT " + TASK_COLUMNS + " FROM analysis_tasks WHERE task_id = ? "
                             + "AND analysis_session_id = ?")) {
            statement.setString(1, taskId);
            statement.setString(2, sessionId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? Optional.of(mapTask(results)) : Optional.empty();
            }
        }
    }

    public List<AnalysisTaskRecord> findRecent(AnalysisTaskStatus status, int limit, int offset)
            throws SQLException {
        return findRecent(sessionRepository.activeSessionId(), status, limit, offset);
    }

    public List<AnalysisTaskRecord> findRecent(String sessionId, AnalysisTaskStatus status, int limit, int offset)
            throws SQLException {
        validatePage(limit, offset);
        String sql = "SELECT " + TASK_COLUMNS + " FROM analysis_tasks"
                + (status == null ? " WHERE analysis_session_id = ?" : " WHERE analysis_session_id = ? AND status = ?")
                + " ORDER BY created_at_utc DESC, task_id LIMIT ? OFFSET ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int parameter = 1;
            statement.setString(parameter++, sessionId);
            if (status != null) {
                statement.setString(parameter++, status.name());
            }
            statement.setInt(parameter++, limit);
            statement.setInt(parameter, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<AnalysisTaskRecord> tasks = new ArrayList<>();
                while (results.next()) {
                    tasks.add(mapTask(results));
                }
                return tasks;
            }
        }
    }

    public List<AnalysisTaskAttemptRecord> findAttempts(String taskId) throws SQLException {
        String sql = "SELECT task_id, attempt_number, worker_id, status, assigned_at_utc, started_at_utc, "
                + "finished_at_utc, error_message FROM analysis_task_attempts WHERE task_id = ? "
                + "ORDER BY attempt_number";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, taskId);
            try (ResultSet results = statement.executeQuery()) {
                List<AnalysisTaskAttemptRecord> attempts = new ArrayList<>();
                while (results.next()) {
                    attempts.add(new AnalysisTaskAttemptRecord(results.getString("task_id"),
                            results.getInt("attempt_number"), results.getString("worker_id"),
                            results.getString("status"), parseInstant(results.getString("assigned_at_utc")),
                            parseInstant(results.getString("started_at_utc")),
                            parseInstant(results.getString("finished_at_utc")),
                            results.getString("error_message")));
                }
                return attempts;
            }
        }
    }

    public Optional<AnalysisTaskResult> findResult(String taskId) throws SQLException {
        String sessionId = sessionRepository.activeSessionId();
        String sql = "SELECT r.task_id, r.worker_id, r.result_json, r.synthetic, "
                + "r.processing_duration_ms, r.collected_at_utc "
                + "FROM analysis_results r JOIN analysis_tasks t ON t.task_id = r.task_id "
                + "WHERE r.task_id = ? AND t.analysis_session_id = ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, taskId);
            statement.setString(2, sessionId);
            try (ResultSet results = statement.executeQuery()) {
                if (!results.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AnalysisTaskResult(results.getString("task_id"),
                        results.getString("worker_id"), results.getString("result_json"),
                        results.getInt("synthetic") == 1, results.getLong("processing_duration_ms"),
                        Instant.parse(results.getString("collected_at_utc"))));
            }
        }
    }

    /** Lists stored results without selecting the task input payload, which can contain sample bytes. */
    public List<AnalysisTaskResult> findRecentResults(int limit, int offset) throws SQLException {
        return findRecentResults(sessionRepository.activeSessionId(), limit, offset);
    }

    public List<AnalysisTaskResult> findRecentResults(String sessionId, int limit, int offset) throws SQLException {
        validatePage(limit, offset);
        String sql = "SELECT r.task_id, r.worker_id, r.result_json, r.synthetic, "
                + "r.processing_duration_ms, r.collected_at_utc FROM analysis_results r "
                + "JOIN analysis_tasks t ON t.task_id = r.task_id WHERE t.analysis_session_id = ? "
                + "ORDER BY r.collected_at_utc DESC, r.task_id LIMIT ? OFFSET ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sessionId);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<AnalysisTaskResult> storedResults = new ArrayList<>();
                while (results.next()) {
                    storedResults.add(new AnalysisTaskResult(results.getString("task_id"),
                            results.getString("worker_id"), results.getString("result_json"),
                            results.getInt("synthetic") == 1, results.getLong("processing_duration_ms"),
                            Instant.parse(results.getString("collected_at_utc"))));
                }
                return storedResults;
            }
        }
    }

    public long countResults() throws SQLException {
        return countResults(sessionRepository.activeSessionId());
    }

    public long countResults(String sessionId) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT COUNT(*) FROM analysis_results r
                     JOIN analysis_tasks t ON t.task_id = r.task_id
                     WHERE t.analysis_session_id = ?
                     """)) {
            statement.setString(1, sessionId);
            try (ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong(1) : 0;
            }
        }
    }

    public long count() throws SQLException {
        return countByStatus(null);
    }

    public long countByStatus(AnalysisTaskStatus status) throws SQLException {
        return countByStatus(sessionRepository.activeSessionId(), status);
    }

    public long countByStatus(String sessionId, AnalysisTaskStatus status) throws SQLException {
        String sql = status == null ? "SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = ?"
                : "SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = ? AND status = ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sessionId);
            if (status != null) {
                statement.setString(2, status.name());
            }
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? results.getLong(1) : 0;
            }
        }
    }

    public long averageProcessingDurationMillis() throws SQLException {
        return averageProcessingDurationMillis(sessionRepository.activeSessionId());
    }

    public long averageProcessingDurationMillis(String sessionId) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT AVG(r.processing_duration_ms) FROM analysis_results r "
                             + "JOIN analysis_tasks t ON t.task_id = r.task_id "
                             + "WHERE t.analysis_session_id = ?")) {
            statement.setString(1, sessionId);
            try (ResultSet results = statement.executeQuery()) {
            return results.next() ? Math.round(results.getDouble(1)) : 0;
            }
        }
    }

    /** Atomically reserves one task and moves the worker from ONLINE to BUSY. */
    public synchronized Optional<AnalysisTaskRecord> claimNext(String workerId, Instant now) throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                String sessionId = sessionRepository.activeSessionId(connection);
                try (PreparedStatement worker = connection.prepareStatement(
                        "UPDATE workers SET status = 'BUSY', last_heartbeat_utc = ? "
                                + "WHERE worker_id = ? AND status = 'ONLINE'")) {
                    worker.setString(1, now.toString());
                    worker.setString(2, workerId);
                    if (worker.executeUpdate() != 1) {
                        connection.commit();
                        return Optional.empty();
                    }
                }

                AnalysisTaskRecord candidate = null;
                try (PreparedStatement select = connection.prepareStatement("SELECT " + TASK_COLUMNS
                        + " FROM analysis_tasks WHERE analysis_session_id = ? AND status = 'PENDING' "
                        + "AND attempts < max_attempts ORDER BY created_at_utc, task_id LIMIT 1")) {
                    select.setString(1, sessionId);
                    try (ResultSet results = select.executeQuery()) {
                    if (results.next()) {
                        candidate = mapTask(results);
                    }
                    }
                }
                if (candidate == null) {
                    setWorkerOnline(connection, workerId, now);
                    connection.commit();
                    return Optional.empty();
                }

                int attemptNumber = candidate.attempts() + 1;
                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE analysis_tasks SET status = 'ASSIGNED', assigned_worker_id = ?, attempts = ?,
                                                  updated_at_utc = ?, started_at_utc = NULL, completed_at_utc = NULL
                        WHERE task_id = ? AND status = 'PENDING'
                        """)) {
                    update.setString(1, workerId);
                    update.setInt(2, attemptNumber);
                    update.setString(3, now.toString());
                    update.setString(4, candidate.taskId());
                    if (update.executeUpdate() != 1) {
                        throw new SQLException("Pending task changed during assignment");
                    }
                }
                try (PreparedStatement attempt = connection.prepareStatement("""
                        INSERT INTO analysis_task_attempts(task_id, attempt_number, worker_id, status, assigned_at_utc)
                        VALUES (?, ?, ?, 'ASSIGNED', ?)
                        """)) {
                    attempt.setString(1, candidate.taskId());
                    attempt.setInt(2, attemptNumber);
                    attempt.setString(3, workerId);
                    attempt.setString(4, now.toString());
                    attempt.executeUpdate();
                }
                AnalysisTaskRecord assigned = new AnalysisTaskRecord(candidate.taskId(), candidate.sourceAgentId(),
                        candidate.sourceBatchId(), candidate.inputJson(), AnalysisTaskStatus.ASSIGNED,
                        workerId, attemptNumber, candidate.maxAttempts(), candidate.createdAt(), now, null, null, null);
                connection.commit();
                return Optional.of(assigned);
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    public synchronized AnalysisTaskRecord markRunning(String taskId, String workerId, Instant now)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                AnalysisTaskRecord task = findById(connection, taskId)
                        .orElseThrow(() -> new TaskNotFoundException(taskId));
                requireAssignedTo(task, workerId, AnalysisTaskStatus.ASSIGNED);
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE analysis_tasks SET status = 'RUNNING', updated_at_utc = ?, started_at_utc = ?
                        WHERE task_id = ? AND assigned_worker_id = ? AND status = 'ASSIGNED'
                        """)) {
                    statement.setString(1, now.toString());
                    statement.setString(2, now.toString());
                    statement.setString(3, taskId);
                    statement.setString(4, workerId);
                    if (statement.executeUpdate() != 1) {
                        throw new TaskConflictException("Task is no longer available to this worker");
                    }
                }
                try (PreparedStatement attempt = connection.prepareStatement("""
                        UPDATE analysis_task_attempts SET status = 'RUNNING', started_at_utc = ?
                        WHERE task_id = ? AND attempt_number = ? AND worker_id = ? AND status = 'ASSIGNED'
                        """)) {
                    attempt.setString(1, now.toString());
                    attempt.setString(2, taskId);
                    attempt.setInt(3, task.attempts());
                    attempt.setString(4, workerId);
                    attempt.executeUpdate();
                }
                AnalysisTaskRecord running = new AnalysisTaskRecord(task.taskId(), task.sourceAgentId(),
                        task.sourceBatchId(), task.inputJson(), AnalysisTaskStatus.RUNNING, workerId,
                        task.attempts(), task.maxAttempts(), task.createdAt(), now, now, null, null);
                connection.commit();
                return running;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    public synchronized AnalysisTaskResult submitResult(String taskId, String workerId, String resultJson,
                                           boolean synthetic, long processingDurationMillis, Instant now)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                Optional<AnalysisTaskResult> existingResult = findResult(connection, taskId);
                if (existingResult.isPresent()) {
                    AnalysisTaskResult existing = existingResult.get();
                    if (existing.workerId().equals(workerId) && existing.resultJson().equals(resultJson)
                            && existing.synthetic() == synthetic
                            && existing.processingDurationMillis() == processingDurationMillis) {
                        connection.commit();
                        return existing;
                    }
                    throw new TaskConflictException("A different result is already stored for this task");
                }

                AnalysisTaskRecord task = findById(connection, taskId)
                        .orElseThrow(() -> new TaskNotFoundException(taskId));
                if ((task.status() != AnalysisTaskStatus.ASSIGNED && task.status() != AnalysisTaskStatus.RUNNING)
                        || !workerId.equals(task.assignedWorkerId())) {
                    throw new TaskConflictException("Task is not assigned to this worker");
                }
                try (PreparedStatement result = connection.prepareStatement("""
                        INSERT INTO analysis_results(task_id, worker_id, result_json, synthetic,
                                                     processing_duration_ms, collected_at_utc)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
                    result.setString(1, taskId);
                    result.setString(2, workerId);
                    result.setString(3, resultJson);
                    result.setInt(4, synthetic ? 1 : 0);
                    result.setLong(5, processingDurationMillis);
                    result.setString(6, now.toString());
                    result.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement("""
                        UPDATE analysis_tasks SET status = 'COMPLETED', updated_at_utc = ?, completed_at_utc = ?,
                                                  last_error = NULL
                        WHERE task_id = ? AND assigned_worker_id = ?
                        """)) {
                    update.setString(1, now.toString());
                    update.setString(2, now.toString());
                    update.setString(3, taskId);
                    update.setString(4, workerId);
                    update.executeUpdate();
                }
                updateAttempt(connection, taskId, task.attempts(), "COMPLETED", now, null);
                setWorkerOnline(connection, workerId, now);
                connection.commit();
                return new AnalysisTaskResult(taskId, workerId, resultJson, synthetic,
                        processingDurationMillis, now);
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    public synchronized AnalysisTaskRecord failTask(String taskId, String workerId, String errorMessage, Instant now)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                AnalysisTaskRecord task = findById(connection, taskId)
                        .orElseThrow(() -> new TaskNotFoundException(taskId));
                if ((task.status() != AnalysisTaskStatus.ASSIGNED && task.status() != AnalysisTaskStatus.RUNNING)
                        || !workerId.equals(task.assignedWorkerId())) {
                    throw new TaskConflictException("Task is not assigned to this worker");
                }
                boolean retry = task.attempts() < task.maxAttempts();
                AnalysisTaskStatus nextStatus = retry ? AnalysisTaskStatus.PENDING : AnalysisTaskStatus.FAILED;
                updateAttempt(connection, taskId, task.attempts(), "FAILED", now, errorMessage);
                updateAfterFailure(connection, taskId, nextStatus, now, errorMessage);
                try (PreparedStatement worker = connection.prepareStatement(
                        "UPDATE workers SET status = 'ERROR', last_heartbeat_utc = ? WHERE worker_id = ?")) {
                    worker.setString(1, now.toString());
                    worker.setString(2, workerId);
                    worker.executeUpdate();
                }
                connection.commit();
                return new AnalysisTaskRecord(task.taskId(), task.sourceAgentId(), task.sourceBatchId(),
                        task.inputJson(), nextStatus, null, task.attempts(), task.maxAttempts(),
                        task.createdAt(), now, task.startedAt(), retry ? null : now, errorMessage);
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    /** Releases unfinished work after a worker error or heartbeat timeout and preserves attempt history. */
    public synchronized int releaseTasksForWorker(String workerId, Instant now, String reason) throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                int changed = releaseTasksForWorker(connection, workerId, now, reason);
                connection.commit();
                return changed;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    /** Marks stale workers OFFLINE and releases all their leases atomically. */
    public synchronized int expireInactiveWorkers(Instant cutoff, Instant now) throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                List<String> staleWorkers = new ArrayList<>();
                try (PreparedStatement select = connection.prepareStatement("""
                        SELECT worker_id FROM workers
                        WHERE status IN ('ONLINE', 'BUSY', 'ERROR') AND last_heartbeat_utc < ?
                        """)) {
                    select.setString(1, cutoff.toString());
                    try (ResultSet results = select.executeQuery()) {
                        while (results.next()) {
                            staleWorkers.add(results.getString(1));
                        }
                    }
                }
                for (String workerId : staleWorkers) {
                    releaseTasksForWorker(connection, workerId, now, "Worker heartbeat timed out");
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE workers SET status = 'OFFLINE'
                            WHERE worker_id = ? AND status IN ('ONLINE', 'BUSY', 'ERROR')
                                  AND last_heartbeat_utc < ?
                            """)) {
                        update.setString(1, workerId);
                        update.setString(2, cutoff.toString());
                        update.executeUpdate();
                    }
                }
                connection.commit();
                return staleWorkers.size();
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    public synchronized boolean markWorkerOfflineAndReleaseTasks(String workerId, Instant now, String reason)
            throws SQLException {
        return updateWorkerStatusAndReleaseTasks(workerId, "OFFLINE", now, reason);
    }

    public synchronized boolean markWorkerErrorAndReleaseTasks(String workerId, Instant now, String reason)
            throws SQLException {
        return updateWorkerStatusAndReleaseTasks(workerId, "ERROR", now, reason);
    }

    private boolean updateWorkerStatusAndReleaseTasks(String workerId, String status, Instant now, String reason)
            throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement worker = connection.prepareStatement(
                        "UPDATE workers SET status = ?, last_heartbeat_utc = ? WHERE worker_id = ?")) {
                    worker.setString(1, status);
                    worker.setString(2, now.toString());
                    worker.setString(3, workerId);
                    if (worker.executeUpdate() != 1) {
                        connection.commit();
                        return false;
                    }
                }
                releaseTasksForWorker(connection, workerId, now, reason);
                connection.commit();
                return true;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    private int releaseTasksForWorker(Connection connection, String workerId, Instant now, String reason)
            throws SQLException {
        String sessionId = sessionRepository.activeSessionId(connection);
        List<AnalysisTaskRecord> activeTasks = new ArrayList<>();
        try (PreparedStatement select = connection.prepareStatement("SELECT " + TASK_COLUMNS
                + " FROM analysis_tasks WHERE analysis_session_id = ? AND assigned_worker_id = ? "
                + "AND status IN ('ASSIGNED', 'RUNNING')")) {
            select.setString(1, sessionId);
            select.setString(2, workerId);
            try (ResultSet results = select.executeQuery()) {
                while (results.next()) {
                    activeTasks.add(mapTask(results));
                }
            }
        }
        for (AnalysisTaskRecord task : activeTasks) {
            boolean retry = task.attempts() < task.maxAttempts();
            updateAttempt(connection, task.taskId(), task.attempts(), retry ? "REQUEUED" : "FAILED", now, reason);
            updateAfterFailure(connection, task.taskId(),
                    retry ? AnalysisTaskStatus.PENDING : AnalysisTaskStatus.FAILED, now, reason);
        }
        return activeTasks.size();
    }

    private void updateAfterFailure(Connection connection, String taskId, AnalysisTaskStatus status,
                                    Instant now, String reason) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement("""
                UPDATE analysis_tasks SET status = ?, assigned_worker_id = NULL, updated_at_utc = ?,
                                          completed_at_utc = ?, last_error = ?
                WHERE task_id = ?
                """)) {
            update.setString(1, status.name());
            update.setString(2, now.toString());
            update.setString(3, status == AnalysisTaskStatus.FAILED ? now.toString() : null);
            update.setString(4, reason);
            update.setString(5, taskId);
            update.executeUpdate();
        }
    }

    private void updateAttempt(Connection connection, String taskId, int attemptNumber, String status,
                               Instant now, String errorMessage) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement("""
                UPDATE analysis_task_attempts SET status = ?, finished_at_utc = ?, error_message = ?
                WHERE task_id = ? AND attempt_number = ?
                """)) {
            update.setString(1, status);
            update.setString(2, now.toString());
            update.setString(3, errorMessage);
            update.setString(4, taskId);
            update.setInt(5, attemptNumber);
            update.executeUpdate();
        }
    }

    private void setWorkerOnline(Connection connection, String workerId, Instant now) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE workers SET status = 'ONLINE', last_heartbeat_utc = ? WHERE worker_id = ?")) {
            update.setString(1, now.toString());
            update.setString(2, workerId);
            update.executeUpdate();
        }
    }

    private Optional<AnalysisTaskRecord> findById(Connection connection, String taskId) throws SQLException {
        String sessionId = sessionRepository.activeSessionId(connection);
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + TASK_COLUMNS + " FROM analysis_tasks WHERE task_id = ? "
                        + "AND analysis_session_id = ?")) {
            statement.setString(1, taskId);
            statement.setString(2, sessionId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? Optional.of(mapTask(results)) : Optional.empty();
            }
        }
    }

    private Optional<AnalysisTaskRecord> findBySource(Connection connection, String agentId, String batchId,
                                                       String sessionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT " + TASK_COLUMNS
                + " FROM analysis_tasks WHERE source_agent_id = ? AND source_batch_id = ? "
                + "AND analysis_session_id = ?")) {
            statement.setString(1, agentId);
            statement.setString(2, batchId);
            statement.setString(3, sessionId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? Optional.of(mapTask(results)) : Optional.empty();
            }
        }
    }

    private Optional<AnalysisTaskResult> findResult(Connection connection, String taskId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT r.task_id, r.worker_id, r.result_json, r.synthetic,
                       r.processing_duration_ms, r.collected_at_utc
                FROM analysis_results r JOIN analysis_tasks t ON t.task_id = r.task_id
                WHERE r.task_id = ? AND t.analysis_session_id = ?
                """)) {
            statement.setString(1, taskId);
            statement.setString(2, sessionRepository.activeSessionId(connection));
            try (ResultSet results = statement.executeQuery()) {
                if (!results.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AnalysisTaskResult(results.getString("task_id"),
                        results.getString("worker_id"), results.getString("result_json"),
                        results.getInt("synthetic") == 1, results.getLong("processing_duration_ms"),
                        Instant.parse(results.getString("collected_at_utc"))));
            }
        }
    }

    private AnalysisTaskRecord mapTask(ResultSet results) throws SQLException {
        return new AnalysisTaskRecord(results.getString("task_id"), results.getString("source_agent_id"),
                results.getString("source_batch_id"), results.getString("input_json"),
                AnalysisTaskStatus.valueOf(results.getString("status")), results.getString("assigned_worker_id"),
                results.getInt("attempts"), results.getInt("max_attempts"),
                Instant.parse(results.getString("created_at_utc")),
                Instant.parse(results.getString("updated_at_utc")),
                parseInstant(results.getString("started_at_utc")),
                parseInstant(results.getString("completed_at_utc")), results.getString("last_error"));
    }

    private Instant parseInstant(String value) {
        return value == null ? null : Instant.parse(value);
    }

    private void requireAssignedTo(AnalysisTaskRecord task, String workerId, AnalysisTaskStatus expectedStatus) {
        if (task.status() != expectedStatus || !workerId.equals(task.assignedWorkerId())) {
            throw new TaskConflictException("Task is not in " + expectedStatus + " state for this worker");
        }
    }

    private void validatePage(int limit, int offset) {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
    }

    private void rollback(Connection connection, Exception exception) {
        try {
            connection.rollback();
        } catch (SQLException rollbackException) {
            exception.addSuppressed(rollbackException);
        }
    }
}
