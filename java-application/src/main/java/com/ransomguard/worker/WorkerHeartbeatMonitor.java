package com.ransomguard.worker;

import org.springframework.scheduling.annotation.Scheduled;

import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Periodically expires silent workers and makes their unfinished work retryable. */
public final class WorkerHeartbeatMonitor {
    private static final Logger LOGGER = Logger.getLogger(WorkerHeartbeatMonitor.class.getName());
    private final WorkerRegistry workerRegistry;

    public WorkerHeartbeatMonitor(WorkerRegistry workerRegistry) {
        this.workerRegistry = workerRegistry;
    }

    @Scheduled(fixedDelayString = "${ransomguard.workers.sweep-interval-ms:5000}")
    public void sweep() {
        try {
            int expired = workerRegistry.expireInactiveWorkers();
            if (expired > 0) {
                LOGGER.warning(() -> "Marked " + expired + " inactive worker(s) OFFLINE and released their tasks");
            }
        } catch (SQLException exception) {
            LOGGER.log(Level.SEVERE, "Could not check worker heartbeats", exception);
        }
    }
}
