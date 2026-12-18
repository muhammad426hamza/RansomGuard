package com.ransomguard.database;

import com.ransomguard.event.EndpointMessage;

import java.sql.Connection;
import java.sql.SQLException;

/** Optional transactional side effect persisted with a validated endpoint batch. */
@FunctionalInterface
public interface EventBatchPersistenceHook {
    void persist(Connection connection, EndpointMessage message, String analysisSessionId) throws SQLException;
}
