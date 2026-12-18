package com.ransomguard.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;

/** Opens short-lived SQLite connections and creates the schema on startup. */
public final class DatabaseManager {
    private static final int CURRENT_SCHEMA_VERSION = 2;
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
                    'analysis_tasks', 'analysis_task_attempts', 'analysis_results',
                    'analysis_sessions', 'active_analysis_session'
                )
                """;
        try (Connection connection = openConnection()) {
            try (Statement statement = connection.createStatement(); ResultSet results = statement.executeQuery(sql)) {
                if (!results.next() || results.getInt(1) != 10) {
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
                if (schemaVersion < 2) {
                    migrateToVersionTwo(connection);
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

    /** Adds durable analysis sessions and tags existing evidence without deleting or rewriting it. */
    private void migrateToVersionTwo(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS analysis_sessions (
                        session_id TEXT PRIMARY KEY,
                        started_at_utc TEXT NOT NULL,
                        ended_at_utc TEXT,
                        CHECK (ended_at_utc IS NULL OR ended_at_utc >= started_at_utc)
                    )
                    """);
            ensureSessionColumn(statement, "event_batches");
            ensureSessionColumn(statement, "events");
            ensureSessionColumn(statement, "alerts");
            ensureSessionColumn(statement, "analysis_tasks");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS active_analysis_session (
                        singleton_id INTEGER PRIMARY KEY CHECK (singleton_id = 1),
                        session_id TEXT NOT NULL REFERENCES analysis_sessions(session_id)
                    )
                    """);
        }

        String activeSessionId = null;
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT session_id FROM active_analysis_session WHERE singleton_id = 1")) {
            if (result.next()) {
                activeSessionId = result.getString(1);
            }
        }
        if (activeSessionId == null) {
            try (Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("""
                         SELECT session_id FROM analysis_sessions
                         WHERE ended_at_utc IS NULL ORDER BY started_at_utc DESC LIMIT 1
                         """)) {
                if (result.next()) {
                    activeSessionId = result.getString(1);
                }
            }
        }
        if (activeSessionId == null) {
            activeSessionId = "session-" + UUID.randomUUID();
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO analysis_sessions(session_id, started_at_utc) VALUES (?, ?)")) {
                statement.setString(1, activeSessionId);
                statement.setString(2, Instant.now().toString());
                statement.executeUpdate();
            }
        }

        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO active_analysis_session(singleton_id, session_id) VALUES (1, ?)
                ON CONFLICT(singleton_id) DO NOTHING
                """)) {
            statement.setString(1, activeSessionId);
            statement.executeUpdate();
        }
        for (String table : new String[]{"event_batches", "events", "alerts", "analysis_tasks"}) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE " + table + " SET analysis_session_id = ? WHERE analysis_session_id IS NULL")) {
                statement.setString(1, activeSessionId);
                statement.executeUpdate();
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX IF NOT EXISTS idx_event_batches_session "
                    + "ON event_batches(analysis_session_id, received_at_utc DESC)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_events_session_time "
                    + "ON events(analysis_session_id, occurred_at_utc DESC, id DESC)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_alerts_session_time "
                    + "ON alerts(analysis_session_id, created_at_utc DESC, id DESC)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_analysis_tasks_session_status "
                    + "ON analysis_tasks(analysis_session_id, status, created_at_utc DESC, task_id)");
            for (String table : new String[]{"event_batches", "events", "alerts", "analysis_tasks"}) {
                statement.execute("CREATE TRIGGER IF NOT EXISTS require_" + table + "_analysis_session_insert "
                        + "BEFORE INSERT ON " + table + " WHEN NEW.analysis_session_id IS NULL "
                        + "OR NOT EXISTS (SELECT 1 FROM analysis_sessions WHERE session_id = NEW.analysis_session_id) "
                        + "BEGIN SELECT RAISE(ABORT, 'valid analysis_session_id is required'); END");
                statement.execute("CREATE TRIGGER IF NOT EXISTS require_" + table + "_analysis_session_update "
                        + "BEFORE UPDATE OF analysis_session_id ON " + table
                        + " WHEN NEW.analysis_session_id IS NULL "
                        + "OR NOT EXISTS (SELECT 1 FROM analysis_sessions WHERE session_id = NEW.analysis_session_id) "
                        + "BEGIN SELECT RAISE(ABORT, 'valid analysis_session_id is required'); END");
            }
        }
    }

    private void ensureSessionColumn(Statement statement, String table) throws SQLException {
        boolean found = false;
        try (ResultSet columns = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (columns.next()) {
                if ("analysis_session_id".equals(columns.getString("name"))) {
                    found = true;
                    break;
                }
            }
        }
        if (!found) {
            statement.execute("ALTER TABLE " + table
                    + " ADD COLUMN analysis_session_id TEXT REFERENCES analysis_sessions(session_id)");
        }
    }
}
