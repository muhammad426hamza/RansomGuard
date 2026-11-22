package com.ransomguard.database;

import com.ransomguard.event.EventValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseManagerMigrationTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void upgradesAnUnversionedExistingDatabaseWithoutDeletingEventRows() throws Exception {
        Path databaseFile = temporaryDirectory.resolve("pre-migration.db");
        DatabaseManager existing = new DatabaseManager(databaseFile);
        EndpointRepository endpoints = new EndpointRepository(existing);
        EventRepository events = new EventRepository(existing, endpoints);
        events.persist(new EventValidator().validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-MIGRATE",
                 "batchId":"BEFORE-MIGRATION","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED","filePath":"C:/synthetic/preserved.txt"}]}
                """));

        try (var connection = existing.openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA user_version = 0");
        }

        DatabaseManager upgraded = new DatabaseManager(databaseFile);
        EventRepository upgradedEvents = new EventRepository(upgraded, new EndpointRepository(upgraded));
        assertEquals(1, upgradedEvents.count());
        assertTrue(upgraded.isHealthy());
        try (var connection = upgraded.openConnection(); Statement statement = connection.createStatement();
             var version = statement.executeQuery("PRAGMA user_version")) {
            assertTrue(version.next());
            assertEquals(1, version.getInt(1));
        }
    }
}
