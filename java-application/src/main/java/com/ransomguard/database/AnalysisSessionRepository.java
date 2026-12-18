package com.ransomguard.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/** Reads and changes the active analysis session while preserving all previous rows. */
public final class AnalysisSessionRepository {
    private final DatabaseManager databaseManager;

    public AnalysisSessionRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    public AnalysisSession activeSession() throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            return activeSession(connection);
        }
    }

    public String activeSessionId() throws SQLException {
        return activeSession().sessionId();
    }

    public AnalysisSession activeSession(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT s.session_id, s.started_at_utc, s.ended_at_utc
                FROM active_analysis_session a
                JOIN analysis_sessions s ON s.session_id = a.session_id
                WHERE a.singleton_id = 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("The active analysis session is missing");
            }
            return new AnalysisSession(result.getString("session_id"),
                    Instant.parse(result.getString("started_at_utc")),
                    parseInstant(result.getString("ended_at_utc")));
        }
    }

    public String activeSessionId(Connection connection) throws SQLException {
        return activeSession(connection).sessionId();
    }

    /**
     * Acquires SQLite's writer reservation before reading the active session. All analysis writes use
     * this gate, so reset and endpoint/task writes serialize across threads and database connections.
     */
    public void lockActiveSession(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE active_analysis_session SET session_id = session_id WHERE singleton_id = 1
                """)) {
            if (statement.executeUpdate() != 1) {
                throw new SQLException("The active analysis session is missing");
            }
        }
    }

    public AnalysisSessionTransition reset() throws SQLException {
        try (Connection connection = databaseManager.openConnection()) {
            connection.setAutoCommit(false);
            try {
                lockActiveSession(connection);
                AnalysisSession previous = activeSession(connection);
                ActiveCounts counts = activeWorkCounts(connection, previous.sessionId());
                if (counts.total() > 0) {
                    throw new ActiveAnalysisTasksException(counts.explanation());
                }

                Instant now = Instant.now();
                try (PreparedStatement close = connection.prepareStatement("""
                        UPDATE analysis_sessions SET ended_at_utc = ?
                        WHERE session_id = ? AND ended_at_utc IS NULL
                        """)) {
                    close.setString(1, now.toString());
                    close.setString(2, previous.sessionId());
                    if (close.executeUpdate() != 1) {
                        throw new SQLException("The active session could not be closed");
                    }
                }

                String nextId = "session-" + UUID.randomUUID();
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO analysis_sessions(session_id, started_at_utc) VALUES (?, ?)
                        """)) {
                    insert.setString(1, nextId);
                    insert.setString(2, now.toString());
                    insert.executeUpdate();
                }
                try (PreparedStatement activate = connection.prepareStatement("""
                        UPDATE active_analysis_session SET session_id = ? WHERE singleton_id = 1
                        """)) {
                    activate.setString(1, nextId);
                    if (activate.executeUpdate() != 1) {
                        throw new SQLException("The new analysis session could not be activated");
                    }
                }
                connection.commit();
                return new AnalysisSessionTransition(previous, new AnalysisSession(nextId, now, null));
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

    private ActiveCounts activeWorkCounts(Connection connection, String sessionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT status, COUNT(*) AS task_count FROM analysis_tasks
                WHERE analysis_session_id = ? AND status IN ('PENDING', 'ASSIGNED', 'RUNNING')
                GROUP BY status
                """)) {
            statement.setString(1, sessionId);
            long pending = 0;
            long assigned = 0;
            long running = 0;
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    switch (results.getString("status")) {
                        case "PENDING" -> pending = results.getLong("task_count");
                        case "ASSIGNED" -> assigned = results.getLong("task_count");
                        case "RUNNING" -> running = results.getLong("task_count");
                        default -> { }
                    }
                }
            }
            return new ActiveCounts(pending, assigned, running);
        }
    }

    private Instant parseInstant(String value) {
        return value == null ? null : Instant.parse(value);
    }

    private record ActiveCounts(long pending, long assigned, long running) {
        private long total() {
            return pending + assigned + running;
        }

        private String explanation() {
            return "Reset is blocked while active analysis work remains: " + pending + " pending, "
                    + assigned + " assigned, " + running + " running. Wait for these tasks to complete "
                    + "or fail, then retry the reset.";
        }
    }
}
