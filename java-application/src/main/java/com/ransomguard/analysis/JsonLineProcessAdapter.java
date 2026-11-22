package com.ransomguard.analysis;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Runs a configured executable with one JSON request line and captures bounded JSON output. */
public final class JsonLineProcessAdapter implements AutoCloseable {
    public static final int DEFAULT_MAX_OUTPUT_BYTES = 1_048_576;
    private static final int MAX_INPUT_BYTES = 1_048_576;
    private final List<String> commandPrefix;
    private final Duration timeout;
    private final int maxOutputBytes;
    private final Semaphore activeProcesses;
    private final ExecutorService streamReaders;

    public JsonLineProcessAdapter(List<String> commandPrefix, Duration timeout,
                                  int maxConcurrentProcesses, int maxOutputBytes) {
        if (commandPrefix == null || commandPrefix.isEmpty()
                || commandPrefix.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("A non-empty executable command is required");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()
                || maxConcurrentProcesses < 1 || maxConcurrentProcesses > 32
                || maxOutputBytes < 1 || maxOutputBytes > DEFAULT_MAX_OUTPUT_BYTES) {
            throw new IllegalArgumentException("Invalid process adapter limits");
        }
        this.commandPrefix = List.copyOf(commandPrefix);
        this.timeout = timeout;
        this.maxOutputBytes = maxOutputBytes;
        this.activeProcesses = new Semaphore(maxConcurrentProcesses);
        AtomicInteger threadNumber = new AtomicInteger();
        this.streamReaders = Executors.newFixedThreadPool(maxConcurrentProcesses * 3, task -> {
            Thread thread = new Thread(task, "ransomguard-process-stream-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    public ProcessExecutionResult execute(String requestJson) throws DetectionEngineException {
        byte[] request = (requestJson + "\n").getBytes(StandardCharsets.UTF_8);
        if (request.length > MAX_INPUT_BYTES) {
            throw new DetectionEngineException("External process request exceeds the 1 MiB limit");
        }
        boolean acquired = false;
        Process process = null;
        Future<String> stdout = null;
        Future<String> stderr = null;
        Future<?> stdin = null;
        try {
            acquired = activeProcesses.tryAcquire(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new DetectionEngineException("External process capacity is busy");
            }
            process = new ProcessBuilder(commandPrefix).start();
            Process child = process;
            stdout = streamReaders.submit(() -> readBounded(child.getInputStream()));
            stderr = streamReaders.submit(() -> readBounded(child.getErrorStream()));
            stdin = streamReaders.submit(() -> writeRequest(child, request));
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                destroy(process);
                throw new DetectionEngineException("External analysis process exceeded its configured timeout");
            }
            stdin.get(2, TimeUnit.SECONDS);
            String output = stdout.get(2, TimeUnit.SECONDS);
            String error = stderr.get(2, TimeUnit.SECONDS);
            return new ProcessExecutionResult(process.exitValue(), output, error);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            if (process != null) {
                destroy(process);
            }
            throw new DetectionEngineException("Interrupted while waiting for external analysis", exception);
        } catch (IOException | ExecutionException | TimeoutException exception) {
            if (process != null) {
                destroy(process);
            }
            throw new DetectionEngineException("Could not complete external analysis process", exception);
        } finally {
            if (process != null && process.isAlive()) {
                destroy(process);
            }
            if (stdout != null) {
                stdout.cancel(true);
            }
            if (stderr != null) {
                stderr.cancel(true);
            }
            if (stdin != null) {
                stdin.cancel(true);
            }
            if (acquired) {
                activeProcesses.release();
            }
        }
    }

    @Override
    public void close() {
        streamReaders.shutdownNow();
    }

    private String readBounded(InputStream input) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > maxOutputBytes) {
                    throw new IOException("External process output exceeded the configured limit");
                }
                output.write(buffer, 0, count);
            }
            try {
                return StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(output.toByteArray())).toString().strip();
            } catch (CharacterCodingException exception) {
                throw new IOException("External process output was not valid UTF-8", exception);
            }
        }
    }

    private Void writeRequest(Process process, byte[] request) throws IOException {
        try (OutputStream input = process.getOutputStream()) {
            input.write(request);
            input.flush();
        }
        return null;
    }

    private void destroy(Process process) {
        process.descendants().forEach(handle -> {
            if (handle.isAlive()) {
                handle.destroy();
            }
        });
        process.destroy();
        try {
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(handle -> {
                    if (handle.isAlive()) {
                        handle.destroyForcibly();
                    }
                });
                process.destroyForcibly();
                process.waitFor(1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }
}
