package com.ransomguard.endpoint;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class EndpointAgent {
    private static final long SHUTDOWN_DRAIN_TIMEOUT_MILLIS = 10_000;

    public static void main(String[] args) throws Exception {
        if (args.length != 1) { System.err.println("Usage: java -jar endpoint-agent.jar <agent.properties>"); return; }
        AgentConfig cfg = AgentConfig.load(Path.of(args[0]));
        EventProcessingQueue queue = new EventProcessingQueue(cfg.queueCapacity());
        FileEventCollector collector = new FileEventCollector(cfg.root(), queue);
        SocketClient client = new SocketClient(cfg);
        EventBatchSerializer serializer = new EventBatchSerializer();
        AtomicBoolean stopped = new AtomicBoolean(false);
        Thread main = Thread.currentThread();
        try (RecursiveDirectoryMonitor monitor = new RecursiveDirectoryMonitor(cfg.root(), collector);
             ParallelEventManager parallel = new ParallelEventManager(cfg.root(),cfg.threads(),cfg.sampleLimit())) {
            Thread watcher = new Thread(() -> {
                try { monitor.run(); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                catch (RuntimeException ex) { System.err.println("Monitor failed: " + ex); }
                finally { stopped.set(true); }
            }, "directory-monitor");
            Thread hook = new Thread(() -> drainMainBeforeExit(watcher, main,
                    SHUTDOWN_DRAIN_TIMEOUT_MILLIS), "endpoint-agent-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            watcher.start();
            try {
                client.send(serializer.serialize(cfg.agentId(), List.of(FileEvent.create(null,"ENDPOINT_CONNECTED",null,"agent"))));
                System.out.println("Monitoring test directory: " + cfg.root());
                while (!stopped.get() || !queue.isEmpty()) {
                    FileEvent first = queue.poll(500);
                    if (first == null) continue;
                    List<FileEvent> batch = new ArrayList<>(); batch.add(first);
                    while (batch.size() < cfg.batchSize()) {
                        FileEvent next = queue.poll(50); if (next == null) break; batch.add(next);
                    }
                    client.send(serializer.serialize(cfg.agentId(),parallel.process(batch)));
                }
            } catch (InterruptedException ex) {
                System.err.println("Agent interrupted; unacknowledged in-memory events may be lost");
                Thread.currentThread().interrupt();
            } finally {
                watcher.interrupt(); monitor.close();
                try { watcher.join(1000); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                try { Runtime.getRuntime().removeShutdownHook(hook); } catch (IllegalStateException ignored) { }
            }
        }
    }

    static void drainMainBeforeExit(Thread watcher, Thread main, long timeoutMillis) {
        if (timeoutMillis < 1) throw new IllegalArgumentException("Shutdown drain timeout must be positive");
        watcher.interrupt();
        try {
            main.join(timeoutMillis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (main.isAlive()) {
            System.err.println("Endpoint shutdown drain timed out; queued in-memory events may be lost");
            main.interrupt();
        }
    }
}
