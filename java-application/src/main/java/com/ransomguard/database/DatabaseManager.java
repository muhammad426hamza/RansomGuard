package com.ransomguard.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Opens short-lived SQLite connections and creates the schema on startup. */
public final class DatabaseManager {
    private static final int CURRENT_SCHEMA_VERSION = 1;
    private final Path databasePath;
    private final String jdbcUrl;

    public DatabaseManager() throws SQLException, IOException {
        this(Path.of(System.getProperty("ransomguard.db.path", "data/ransomguard.db")));
    }

    public DatabaseManager(Path databasePath) throws SQLException, IOException {
        this.databasePath = databasePath.toAbsolutePath().normalize();
        Path parent = this.databasePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        this.jdbcUrl = "jdbc:sqlite:" + this.databasePath;
        initializeSchema();
    }

    public Path databasePath() {
        return databasePath;
    }

    public Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
        } catch (SQLException exception) {
            connection.close();
            throw exception;
        }
        return connection;
    }

    /** Returns true only when the database can be opened and the expected schema is present. */
    public boolean isHealthy() {
        String sql = """
                SELECT COUNT(*) FROM sqlite_master
                WHERE type = 'table' AND name IN (
                    'endpoints', 'event_batches', 'events', 'alerts', 'workers',
                    'analysis_tasks', 'analysis_task_attempts', 'analysis_results'
                )
                """;
        try (Connection connection = openConnection()) {
            try (Statement statement = connection.createStatement(); ResultSet results = statement.executeQuery(sql)) {
                if (!results.next() || results.getInt(1) != 8) {
                    return false;
                }
            }
            try (Statement statement = connection.createStatement();
                 ResultSet version = statement.executeQuery("PRAGMA user_version")) {
                return version.next() && version.getInt(1) == CURRENT_SCHEMA_VERSION;
            }
        } catch (SQLException exception) {
            return false;
        }
    }

    private void initializeSchema() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
            int schemaVersion;
            try (ResultSet result = statement.executeQuery("PRAGMA user_version")) {
                schemaVersion = result.next() ? result.getInt(1) : 0;
            }
            if (schemaVersion > CURRENT_SCHEMA_VERSION) {
                throw new SQLException("Database schema version " + schemaVersion
                        + " is newer than this application supports");
            }

            connection.setAutoCommit(false);
            try {
                createEndpointSchema(statement);
                if (schemaVersion < 1) {
                    migrateToVersionOne(statement);
                }
                statement.execute("PRAGMA user_version = " + CURRENT_SCHEMA_VERSION);
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    private void createEndpointSchema(Statement statement) throws SQLException {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS endpoints (
                        agent_id TEXT PRIMARY KEY,
                        first_seen_utc TEXT NOT NULL,
                        last_seen_utc TEXT NOT NULL,
                        status TEXT NOT NULL DEFAULT 'UNKNOWN'
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS event_batches (
                        agent_id TEXT NOT NULL REFERENCES endpoints(agent_id) ON DELETE CASCADE,
                        batch_id TEXT NOT NULL,
                        content_sha256 TEXT NOT NULL,
                        received_at_utc TEXT NOT NULL,
                        PRIMARY KEY(agent_id, batch_id)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS events (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        agent_id TEXT NOT NULL REFERENCES endpoints(agent_id) ON DELETE CASCADE,
                        batch_id TEXT NOT NULL,
                        event_index INTEGER NOT NULL,
                        event_type TEXT NOT NULL,
                        occurred_at_utc TEXT NOT NULL,
                        received_at_utc TEXT NOT NULL,
                        file_path TEXT,
                        payload_json TEXT NOT NULL,
                        FOREIGN KEY(agent_id, batch_id) REFERENCES event_batches(agent_id, batch_id) ON DELETE CASCADE,
                        UNIQUE(agent_id, batch_id, event_index)
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_events_agent_time ON events(agent_id, occurred_at_utc DESC, id DESC)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_events_type_time ON events(event_type, occurred_at_utc DESC, id DESC)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS alerts (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        agent_id TEXT NOT NULL REFERENCES endpoints(agent_id) ON DELETE CASCADE,
                        event_id INTEGER REFERENCES events(id) ON DELETE SET NULL,
                        severity TEXT NOT NULL,
                        risk_score REAL,
                        summary TEXT NOT NULL,
                        created_at_utc TEXT NOT NULL,
                        details_json TEXT NOT NULL DEFAULT '{}'
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS idx_alerts_created ON alerts(created_at_utc DESC, id DESC)");
    }

    /** Adds worker and distributed-task storage without changing existing endpoint data. */
    private void migrateToVersionOne(Statement statement) throws SQLException {
        statement.execute("""
                CREATE TABLE IF NOT EXISTS workers (
                    worker_id TEXT PRIMARY KEY,
                    worker_name TEXT NOT NULL,
                    capabilities_json TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('ONLINE', 'BUSY', 'OFFLINE', 'ERROR')),
                    registered_at_utc TEXT NOT NULL,
                    last_heartbeat_utc TEXT NOT NULL
                )
                """);
        statement.execute("""
                CREATE TABLE IF NOT EXISTS analysis_tasks (
                    task_id TEXT PRIMARY KEY,
                    source_agent_id TEXT NOT NULL,
                    source_batch_id TEXT NOT NULL,
                    input_json TEXT NOT NULL,
                    status TEXT NOT NULL CHECK(status IN ('PENDING', 'ASSIGNED', 'RUNNING', 'COMPLETED', 'FAILED')),
                    assigned_worker_id TEXT REFERENCES workers(worker_id) ON DELETE SET NULL,
                    attempts INTEGER NOT NULL DEFAULT 0 CHECK(attempts >= 0),
                    max_attempts INTEGER NOT NULL CHECK(max_attempts >= 1),
                    created_at_utc TEXT NOT NULL,
                    updated_at_utc TEXT NOT NULL,
                    started_at_utc TEXT,
                    completed_at_utc TEXT,
                    last_error TEXT,
                    UNIQUE(source_agent_id, source_batch_id),
                    FOREIGN KEY(source_agent_id, source_batch_id)
                        REFERENCES event_batches(agent_id, batch_id) ON DELETE CASCADE
                )
                """);
        statement.execute("CREATE INDEX IF NOT EXISTS idx_analysis_tasks_status_created "
                + "ON analysis_tasks(status, created_at_utc, task_id)");
        statement.execute("CREATE INDEX IF NOT EXISTS idx_analysis_tasks_worker_status "
                + "ON analysis_tasks(assigned_worker_id, status)");
        statement.execute("""
                CREATE TABLE IF NOT EXISTS analysis_task_attempts (
                    task_id TEXT NOT NULL REFERENCES analysis_tasks(task_id) ON DELETE CASCADE,
                    attempt_number INTEGER NOT NULL CHECK(attempt_number >= 1),
                    worker_id TEXT REFERENCES workers(worker_id) ON DELETE SET NULL,
                    status TEXT NOT NULL CHECK(status IN ('ASSIGNED', 'RUNNING', 'COMPLETED', 'FAILED', 'REQUEUED')),
                    assigned_at_utc TEXT NOT NULL,
                    started_at_utc TEXT,
                    finished_at_utc TEXT,
                    error_message TEXT,
                    PRIMARY KEY(task_id, attempt_number)
                )
                """);
        statement.execute("CREATE INDEX IF NOT EXISTS idx_task_attempts_worker "
                + "ON analysis_task_attempts(worker_id, assigned_at_utc DESC)");
        statement.execute("""
                CREATE TABLE IF NOT EXISTS analysis_results (
                    task_id TEXT PRIMARY KEY REFERENCES analysis_tasks(task_id) ON DELETE CASCADE,
                    worker_id TEXT NOT NULL REFERENCES workers(worker_id),
                    result_json TEXT NOT NULL,
                    synthetic INTEGER NOT NULL CHECK(synthetic IN (0, 1)),
                    processing_duration_ms INTEGER NOT NULL CHECK(processing_duration_ms >= 0),
                    collected_at_utc TEXT NOT NULL
                )
                """);
        statement.execute("CREATE INDEX IF NOT EXISTS idx_analysis_results_collected "
                + "ON analysis_results(collected_at_utc DESC)");
    }
}
