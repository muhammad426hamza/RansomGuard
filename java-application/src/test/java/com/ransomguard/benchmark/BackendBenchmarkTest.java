package com.ransomguard.benchmark;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendBenchmarkTest {
    @Test
    void runsTheSyntheticDatabaseBackedQueueBenchmark() throws Exception {
        BackendBenchmark.ScenarioResult result = BackendBenchmark.runScenario(2, 8, 20);

        assertEquals(2, result.workerCount());
        assertEquals(8, result.tasks());
        assertTrue(result.elapsedNanos() > 0);
        assertTrue(result.tasksPerSecond() > 0);
        assertTrue(result.averageProcessingMillis() >= 0);
    }
}
