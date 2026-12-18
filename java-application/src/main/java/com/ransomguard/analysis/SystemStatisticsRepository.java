package com.ransomguard.analysis;

import com.ransomguard.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Reads system metrics from persisted rows; no estimated counters are used. */
public final class SystemStatisticsRepository {
    private static final String STATISTICS_SQL = """
            WITH active AS (
              SELECT s.session_id, s.started_at_utc
              FROM active_analysis_session a
              JOIN analysis_sessions s ON s.session_id = a.session_id
              WHERE a.singleton_id = 1
            )
            SELECT
              (SELECT session_id FROM active) AS active_session_id,
              (SELECT started_at_utc FROM active) AS active_session_started_at_utc,
              (SELECT COUNT(*) FROM workers) AS total_workers,
              (SELECT COUNT(*) FROM workers WHERE status = 'ONLINE') AS online_workers,
              (SELECT COUNT(*) FROM workers WHERE status = 'BUSY') AS busy_workers,
              (SELECT COUNT(*) FROM workers WHERE status = 'OFFLINE') AS offline_workers,
              (SELECT COUNT(*) FROM workers WHERE status = 'ERROR') AS error_workers,
              (SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = (SELECT session_id FROM active)
                AND status = 'PENDING') AS pending_tasks,
              (SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = (SELECT session_id FROM active)
                AND status = 'ASSIGNED') AS assigned_tasks,
              (SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = (SELECT session_id FROM active)
                AND status = 'RUNNING') AS running_tasks,
              (SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = (SELECT session_id FROM active)
                AND status = 'COMPLETED') AS completed_tasks,
              (SELECT COUNT(*) FROM analysis_tasks WHERE analysis_session_id = (SELECT session_id FROM active)
                AND status = 'FAILED') AS failed_tasks,
              (SELECT COUNT(*) FROM events WHERE analysis_session_id = (SELECT session_id FROM active)) AS total_events,
              (SELECT COUNT(*) FROM event_batches WHERE analysis_session_id = (SELECT session_id FROM active))
                AS processed_batches,
              (SELECT COALESCE(AVG(r.processing_duration_ms), 0) FROM analysis_results r
                JOIN analysis_tasks t ON t.task_id = r.task_id
                WHERE t.analysis_session_id = (SELECT session_id FROM active)) AS average_task_processing_ms
            """;

    private final DatabaseManager databaseManager;

    public SystemStatisticsRepository(DatabaseManager databaseManager) {
        this.databaseManager = databaseManager;
    }

    public SystemStatistics read() throws SQLException {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement(STATISTICS_SQL);
             ResultSet results = statement.executeQuery()) {
            if (!results.next()) {
                throw new SQLException("Statistics query returned no row");
            }
            return new SystemStatistics(results.getLong("total_workers"), results.getLong("online_workers"),
                    results.getLong("busy_workers"), results.getLong("offline_workers"),
                    results.getLong("error_workers"), results.getLong("pending_tasks"),
                    results.getLong("assigned_tasks"), results.getLong("running_tasks"), results.getLong("completed_tasks"),
                    results.getLong("failed_tasks"), results.getLong("total_events"),
                    results.getLong("processed_batches"), results.getDouble("average_task_processing_ms"),
                    results.getString("active_session_id"), results.getString("active_session_started_at_utc"));
        }
    }
}
