package com.ransomguard.database;

import com.ransomguard.event.EndpointEvent;
import com.ransomguard.event.EndpointMessage;
import com.ransomguard.event.EventType;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;

public final class EventRepository {
    private final DatabaseManager databaseManager;
    private final EndpointRepository endpointRepository;
    private final AnalysisSessionRepository sessionRepository;

    public EventRepository(DatabaseManager databaseManager, EndpointRepository endpointRepository) {
        this(databaseManager, endpointRepository, new AnalysisSessionRepository(databaseManager));
    }

    public EventRepository(DatabaseManager databaseManager, EndpointRepository endpointRepository,
                           AnalysisSessionRepository sessionRepository) {
        this.databaseManager = databaseManager;
        this.endpointRepository = endpointRepository;
        this.sessionRepository = sessionRepository;
    }

    /** Saves the endpoint update and every event as one transaction. */
    public int persist(EndpointMessage message) throws SQLException {
        return persist(message, (connection, validatedMessage, analysisSessionId) -> { });
    }

    /** Saves endpoint events and their optional durable work item in one transaction. */
    public int persist(EndpointMessage message, EventBatchPersistenceHook sideEffect) throws SQLException {
        Instant receivedAt = Instant.now();
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                endpointRepository.upsert(connection, message.agentId(), receivedAt, endpointStatus(message));
                String analysisSessionId = sessionRepository.activeSessionId(connection);
                String contentHash = contentHash(message);
                if (!insertBatch(connection, message, analysisSessionId, contentHash, receivedAt)) {
                    String existingHash = findBatchHash(connection, message.agentId(), message.batchId());
                    if (!contentHash.equals(existingHash)) {
                        throw new SQLException("batchId was already used with different message content");
                    }
                    connection.commit();
                    return 0;
                }
                int inserted = insertEvents(connection, message, receivedAt, analysisSessionId);
                if (inserted != message.events().size()) {
                    throw new SQLException("Not all events were stored for the batch");
                }
                sideEffect.persist(connection, message, analysisSessionId);
                connection.commit();
                return inserted;
            } catch (SQLException | RuntimeException exception) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackException) {
                    exception.addSuppressed(rollbackException);
                }
                throw exception;
            }
        }
    }

    public List<StoredEvent> findRecent(int limit, int offset) throws SQLException {
        return findRecent(sessionRepository.activeSessionId(), limit, offset);
    }

    public List<StoredEvent> findRecent(String analysisSessionId, int limit, int offset) throws SQLException {
        validatePage(limit, offset);
        String sql = """
                SELECT id, agent_id, batch_id, event_index, event_type, occurred_at_utc,
                       received_at_utc, file_path, payload_json
                FROM events WHERE analysis_session_id = ?
                ORDER BY occurred_at_utc DESC, id DESC LIMIT ? OFFSET ?
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, analysisSessionId);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<StoredEvent> events = new ArrayList<>();
                while (results.next()) {
                    events.add(mapEvent(results));
                }
                return events;
            }
        }
    }

    public long count() throws SQLException {
        return count(sessionRepository.activeSessionId());
    }

    public long count(String analysisSessionId) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM events WHERE analysis_session_id = ?")) {
            statement.setString(1, analysisSessionId);
            try (ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong(1) : 0;
            }
        }
    }

    private int insertEvents(Connection connection, EndpointMessage message, Instant receivedAt,
                             String analysisSessionId) throws SQLException {
        String sql = """
                INSERT INTO events(agent_id, batch_id, analysis_session_id, event_index, event_type, occurred_at_utc,
                                   received_at_utc, file_path, payload_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        int inserted = 0;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < message.events().size(); index++) {
                EndpointEvent event = message.events().get(index);
                statement.setString(1, message.agentId());
                statement.setString(2, message.batchId());
                statement.setString(3, analysisSessionId);
                statement.setInt(4, index);
                statement.setString(5, event.eventType().name());
                statement.setString(6, event.occurredAt().toString());
                statement.setString(7, receivedAt.toString());
                statement.setString(8, event.filePath());
                statement.setString(9, event.payloadJson());
                inserted += statement.executeUpdate();
            }
        }
        return inserted;
    }

    private boolean insertBatch(Connection connection, EndpointMessage message, String analysisSessionId,
                                String contentHash, Instant receivedAt) throws SQLException {
        String sql = """
                INSERT INTO event_batches(agent_id, batch_id, analysis_session_id, content_sha256, received_at_utc)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(agent_id, batch_id) DO NOTHING
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, message.agentId());
            statement.setString(2, message.batchId());
            statement.setString(3, analysisSessionId);
            statement.setString(4, contentHash);
            statement.setString(5, receivedAt.toString());
            return statement.executeUpdate() == 1;
        }
    }

    private String findBatchHash(Connection connection, String agentId, String batchId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT content_sha256 FROM event_batches WHERE agent_id = ? AND batch_id = ?")) {
            statement.setString(1, agentId);
            statement.setString(2, batchId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? results.getString(1) : null;
            }
        }
    }

    private String contentHash(EndpointMessage message) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateDigest(digest, message.agentId());
            updateDigest(digest, message.batchId());
            updateDigest(digest, message.generatedAt().toString());
            for (EndpointEvent event : message.events()) {
                updateDigest(digest, event.eventType().name());
                updateDigest(digest, event.occurredAt().toString());
                updateDigest(digest, event.filePath());
                updateDigest(digest, event.payloadJson());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private void updateDigest(MessageDigest digest, String value) {
        if (value == null) {
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(-1).array());
            return;
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private String endpointStatus(EndpointMessage message) {
        String status = "UNKNOWN";
        for (EndpointEvent event : message.events()) {
            if (event.eventType() == EventType.ENDPOINT_CONNECTED) {
                status = "CONNECTED";
            } else if (event.eventType() == EventType.ENDPOINT_DISCONNECTED) {
                status = "DISCONNECTED";
            }
        }
        return status;
    }

    private StoredEvent mapEvent(ResultSet results) throws SQLException {
        return new StoredEvent(results.getLong("id"), results.getString("agent_id"),
                results.getString("batch_id"), results.getInt("event_index"),
                results.getString("event_type"), results.getString("occurred_at_utc"),
                results.getString("received_at_utc"), results.getString("file_path"),
                results.getString("payload_json"));
    }

    private void validatePage(int limit, int offset) {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
    }
}
