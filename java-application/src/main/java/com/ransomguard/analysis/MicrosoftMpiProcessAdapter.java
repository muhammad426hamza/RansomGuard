package com.ransomguard.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Process boundary for Microsoft MPI's mpiexec launcher and the native JSON worker. */
public final class MicrosoftMpiProcessAdapter implements DetectionEngine, AutoCloseable {
    private final ExternalProcessDetectionEngine delegate;

    public MicrosoftMpiProcessAdapter(String launcher, List<String> launcherArguments, int rankCount,
                                      int gpuRankCount, String workerExecutable, Duration timeout,
                                      ObjectMapper objectMapper) {
        if (launcher == null || launcher.isBlank() || workerExecutable == null || workerExecutable.isBlank()) {
            throw new IllegalArgumentException("Microsoft MPI launcher and worker executable must be configured");
        }
        if (launcherArguments == null || launcherArguments.size() > 32
                || launcherArguments.stream().anyMatch(value -> value == null || value.isBlank()
                    || value.length() > 4096 || value.chars().anyMatch(Character::isISOControl))) {
            throw new IllegalArgumentException("Microsoft MPI launcher arguments must contain at most 32 printable tokens");
        }
        if (rankCount < 1 || rankCount > 256) {
            throw new IllegalArgumentException("Microsoft MPI rank count must be between 1 and 256");
        }
        if (gpuRankCount < 0 || gpuRankCount > rankCount) {
            throw new IllegalArgumentException("Microsoft MPI GPU rank count must be between 0 and rank count");
        }

        List<String> command = new ArrayList<>();
        command.add(launcher);
        command.addAll(launcherArguments);
        command.addAll(List.of("-n", Integer.toString(rankCount), workerExecutable,
                "--json-stdin", "--gpu-ranks", Integer.toString(gpuRankCount)));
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
