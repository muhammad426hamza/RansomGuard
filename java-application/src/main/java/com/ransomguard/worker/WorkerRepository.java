package com.ransomguard.worker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class WorkerRepository {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };
    private final DatabaseManager databaseManager;
    private final ObjectMapper objectMapper;

    public WorkerRepository(DatabaseManager databaseManager, ObjectMapper objectMapper) {
        this.databaseManager = databaseManager;
        this.objectMapper = objectMapper;
    }

    public WorkerRecord register(String workerId, String name, List<String> capabilities, Instant now)
            throws SQLException {
        String sql = """
                INSERT INTO workers(worker_id, worker_name, capabilities_json, status,
                                    registered_at_utc, last_heartbeat_utc)
                VALUES (?, ?, ?, 'ONLINE', ?, ?)
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, workerId);
            statement.setString(2, name);
            statement.setString(3, writeCapabilities(capabilities));
            statement.setString(4, now.toString());
            statement.setString(5, now.toString());
            statement.executeUpdate();
        }
        return new WorkerRecord(workerId, name, capabilities, WorkerStatus.ONLINE, now, now);
    }

    public Optional<WorkerRecord> findById(String workerId) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(selectWorker() + " WHERE worker_id = ?")) {
            statement.setString(1, workerId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? Optional.of(mapWorker(results)) : Optional.empty();
            }
        }
    }

    public List<WorkerRecord> findAll(int limit, int offset) throws SQLException {
        validatePage(limit, offset);
        String sql = selectWorker() + " ORDER BY registered_at_utc DESC, worker_id LIMIT ? OFFSET ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, limit);
            statement.setInt(2, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<WorkerRecord> workers = new ArrayList<>();
                while (results.next()) {
                    workers.add(mapWorker(results));
                }
                return workers;
            }
        }
    }

    public long count() throws SQLException {
        return countByStatus(null);
    }

    public long countByStatus(WorkerStatus status) throws SQLException {
        String sql = status == null ? "SELECT COUNT(*) FROM workers" : "SELECT COUNT(*) FROM workers WHERE status = ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            if (status != null) {
                statement.setString(1, status.name());
            }
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? results.getLong(1) : 0;
            }
        }
    }

    public WorkerRecord heartbeat(String workerId, WorkerStatus requestedStatus, Instant now)
            throws SQLException {
        String sql = """
                UPDATE workers SET
                    status = CASE WHEN status = 'BUSY' AND ? = 'ONLINE' THEN status ELSE ? END,
                    last_heartbeat_utc = ?
                WHERE worker_id = ?
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, requestedStatus.name());
            statement.setString(2, requestedStatus.name());
            statement.setString(3, now.toString());
            statement.setString(4, workerId);
            if (statement.executeUpdate() == 0) {
                return null;
            }
        }
        return findById(workerId).orElse(null);
    }

    private String selectWorker() {
        return "SELECT worker_id, worker_name, capabilities_json, status, registered_at_utc, last_heartbeat_utc "
                + "FROM workers";
    }

    private WorkerRecord mapWorker(ResultSet results) throws SQLException {
        try {
            return new WorkerRecord(results.getString("worker_id"), results.getString("worker_name"),
                    objectMapper.readValue(results.getString("capabilities_json"), STRING_LIST),
                    WorkerStatus.valueOf(results.getString("status")),
                    Instant.parse(results.getString("registered_at_utc")),
                    Instant.parse(results.getString("last_heartbeat_utc")));
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new SQLException("Stored worker record is invalid", exception);
        }
    }

    private String writeCapabilities(List<String> capabilities) throws SQLException {
        try {
            return objectMapper.writeValueAsString(capabilities);
        } catch (JsonProcessingException exception) {
            throw new SQLException("Could not serialize worker capabilities", exception);
        }
    }

    private void validatePage(int limit, int offset) {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
    }
}
