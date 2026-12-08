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
        this(launcher, List.of(), rankCount, workerExecutable, timeout, objectMapper);
    }

    public OpenMpiProcessAdapter(String launcher, List<String> launcherArguments, int rankCount,
                                 String workerExecutable, Duration timeout, ObjectMapper objectMapper) {
        if (launcher == null || launcher.isBlank() || workerExecutable == null || workerExecutable.isBlank()) {
            throw new IllegalArgumentException("OpenMPI launcher and worker executable must be configured");
        }
        if (launcherArguments == null || launcherArguments.size() > 32
                || launcherArguments.stream().anyMatch(value -> value == null || value.isBlank()
                    || value.length() > 4096 || value.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("OpenMPI launcher arguments must contain at most 32 printable tokens");
        }
        if (rankCount < 1 || rankCount > 256) {
            throw new IllegalArgumentException("OpenMPI rank count must be between 1 and 256");
        }
        List<String> command = new ArrayList<>();
        command.add(launcher);
        command.addAll(launcherArguments);
        command.addAll(List.of("-np", Integer.toString(rankCount), workerExecutable, "--json-stdin"));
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
