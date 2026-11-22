package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Optional process boundary for an agreed OpenMPI worker executable; it is not an MPI implementation itself. */
public final class OpenMpiProcessAdapter implements DetectionEngine, AutoCloseable {
    private final ExternalProcessDetectionEngine delegate;

    public OpenMpiProcessAdapter(String launcher, int rankCount, String workerExecutable,
                                 Duration timeout, ObjectMapper objectMapper) {
        if (launcher == null || launcher.isBlank() || workerExecutable == null || workerExecutable.isBlank()) {
            throw new IllegalArgumentException("OpenMPI launcher and worker executable must be configured");
        }
        if (rankCount < 1 || rankCount > 256) {
            throw new IllegalArgumentException("OpenMPI rank count must be between 1 and 256");
        }
        List<String> command = new ArrayList<>(List.of(launcher, "-n", Integer.toString(rankCount),
                workerExecutable, "--json-stdin"));
        this.delegate = new ExternalProcessDetectionEngine(command, timeout, 1, objectMapper);
    }

    @Override
    public AnalysisResult analyze(AnalysisRequest request) throws DetectionEngineException {
        return delegate.analyze(request);
    }

    @Override
    public void close() {
        delegate.close();
    }
}
