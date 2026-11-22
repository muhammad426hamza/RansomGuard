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

    public AlertRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    public long save(String agentId, Long eventId, String severity, Double riskScore,
                     String summary, Instant createdAt, String detailsJson) throws SQLException {
        String sql = """
                INSERT INTO alerts(agent_id, event_id, severity, risk_score, summary, created_at_utc, details_json)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, agentId);
            if (eventId == null) statement.setNull(2, java.sql.Types.INTEGER);
            else statement.setLong(2, eventId);
            statement.setString(3, severity);
            if (riskScore == null) statement.setNull(4, java.sql.Types.REAL);
            else statement.setDouble(4, riskScore);
            statement.setString(5, summary);
            statement.setString(6, createdAt.toString());
            statement.setString(7, detailsJson == null ? "{}" : detailsJson);
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) throw new SQLException("SQLite did not return an alert id");
                return keys.getLong(1);
            }
        }
    }

    public List<StoredAlert> findRecent(int limit, int offset) throws SQLException {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
        String sql = """
                SELECT id, agent_id, event_id, severity, risk_score, summary, created_at_utc, details_json
                FROM alerts ORDER BY created_at_utc DESC, id DESC LIMIT ? OFFSET ?
                """;
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, limit);
            statement.setInt(2, offset);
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
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM alerts");
             ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong(1) : 0;
        }
    }
}
