package com.ransomguard.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class EndpointRepository {
    private final DatabaseManager databaseManager;

    public EndpointRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    void upsert(Connection connection, String agentId, Instant receivedAt, String status) throws SQLException {
        String sql = """
                INSERT INTO endpoints(agent_id, first_seen_utc, last_seen_utc, status)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(agent_id) DO UPDATE SET
                    last_seen_utc = excluded.last_seen_utc,
                    status = CASE WHEN excluded.status = 'UNKNOWN'
                                  THEN endpoints.status ELSE excluded.status END
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            String timestamp = receivedAt.toString();
            statement.setString(1, agentId);
            statement.setString(2, timestamp);
            statement.setString(3, timestamp);
            statement.setString(4, status);
            statement.executeUpdate();
        }
    }

    public List<StoredEndpoint> findAll(int limit, int offset) throws SQLException {
        validatePage(limit, offset);
        String sql = "SELECT agent_id, first_seen_utc, last_seen_utc, status "
                + "FROM endpoints ORDER BY last_seen_utc DESC, agent_id LIMIT ? OFFSET ?";
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, limit);
            statement.setInt(2, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<StoredEndpoint> endpoints = new ArrayList<>();
                while (results.next()) {
                    endpoints.add(new StoredEndpoint(results.getString("agent_id"),
                            results.getString("first_seen_utc"), results.getString("last_seen_utc"),
                            results.getString("status")));
                }
                return endpoints;
            }
        }
    }

    public long count() throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM endpoints");
             ResultSet results = statement.executeQuery()) {
            return results.next() ? results.getLong(1) : 0;
        }
    }

    private void validatePage(int limit, int offset) {
        if (limit < 1 || limit > 1_000 || offset < 0) {
            throw new IllegalArgumentException("Page limit must be 1..1000 and offset must be non-negative");
        }
    }
}
