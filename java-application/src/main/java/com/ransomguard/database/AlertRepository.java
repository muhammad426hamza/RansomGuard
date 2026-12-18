package com.ransomguard.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Storage for alerts produced by a detection engine; endpoint events do not create alerts by themselves. */
public final class AlertRepository {
    private final DatabaseManager databaseManager;
    private final AnalysisSessionRepository sessionRepository;

    public AlertRepository(DatabaseManager databaseManager) {
        this(databaseManager, new AnalysisSessionRepository(databaseManager));
    }

    public AlertRepository(DatabaseManager databaseManager, AnalysisSessionRepository sessionRepository) {
        this.databaseManager = databaseManager;
        this.sessionRepository = sessionRepository;
    }

    public long save(String agentId, Long eventId, String severity, Double riskScore,
                     String summary, Instant createdAt, String detailsJson) throws SQLException {
        String sql = """
                INSERT INTO alerts(agent_id, event_id, analysis_session_id, severity, risk_score, summary,
                                   created_at_utc, details_json)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                sessionRepository.lockActiveSession(connection);
                String sessionId = sessionRepository.activeSessionId(connection);
                try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
                    statement.setString(1, agentId);
                    if (eventId == null) statement.setNull(2, java.sql.Types.INTEGER);
                    else statement.setLong(2, eventId);
                    statement.setString(3, sessionId);
                    statement.setString(4, severity);
                    if (riskScore == null) statement.setNull(5, java.sql.Types.REAL);
                    else statement.setDouble(5, riskScore);
                    statement.setString(6, summary);
                    statement.setString(7, createdAt.toString());
                    statement.setString(8, detailsJson == null ? "{}" : detailsJson);
                    statement.executeUpdate();
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (!keys.next()) throw new SQLException("SQLite did not return an alert id");
                        long id = keys.getLong(1);
                        connection.commit();
                        return id;
                    }
                }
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

    public List<StoredAlert> findRecent(int limit, int offset) throws SQLException {
        return findRecent(sessionRepository.activeSessionId(), limit, offset);
    }

    public List<StoredAlert> findRecent(String sessionId, int limit, int offset) throws SQLException {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
        String sql = """
                SELECT id, agent_id, event_id, severity, risk_score, summary, created_at_utc, details_json
                FROM alerts WHERE analysis_session_id = ?
                ORDER BY created_at_utc DESC, id DESC LIMIT ? OFFSET ?
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, sessionId);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<StoredAlert> alerts = new ArrayList<>();
                while (results.next()) {
                    long eventIdValue = results.getLong("event_id");
                    Long eventId = results.wasNull() ? null : eventIdValue;
                    double scoreValue = results.getDouble("risk_score");
                    Double score = results.wasNull() ? null : scoreValue;
                    alerts.add(new StoredAlert(results.getLong("id"), results.getString("agent_id"), eventId,
                            results.getString("severity"), score, results.getString("summary"),
                            results.getString("created_at_utc"), results.getString("details_json")));
                }
                return alerts;
            }
        }
    }

    public long count() throws SQLException {
        return count(sessionRepository.activeSessionId());
    }

    public long count(String sessionId) throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM alerts WHERE analysis_session_id = ?")) {
            statement.setString(1, sessionId);
            try (ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong(1) : 0;
            }
        }
    }
}
