package com.ransomguard.database;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** Opens short-lived SQLite connections and creates the schema on startup. */
public final class DatabaseManager {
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

    private void initializeSchema() throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl);
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA foreign_keys = ON");
            statement.execute("PRAGMA busy_timeout = 5000");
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
    }
}
