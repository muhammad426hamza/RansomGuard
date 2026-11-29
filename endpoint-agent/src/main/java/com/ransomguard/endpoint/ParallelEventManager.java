package com.ransomguard.endpoint;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

public final class ParallelEventManager implements AutoCloseable {
    private final ExecutorService pool;
    private final Path root;
    private final int sampleLimit;
    public ParallelEventManager(Path root, int threads, int sampleLimit) {
        pool = Executors.newFixedThreadPool(threads); this.root = root; this.sampleLimit = sampleLimit;
    }
    public List<FileEvent> process(List<FileEvent> events) throws InterruptedException {
        List<Callable<FileEvent>> jobs = new ArrayList<>();
        for (FileEvent e : events) jobs.add(new EventProcessor(root, e, sampleLimit));
        List<Future<FileEvent>> futures = pool.invokeAll(jobs);
        List<FileEvent> result = new ArrayList<>();
        // Futures are read in submission order, regardless of completion order.
        for (int i = 0; i < futures.size(); i++) {
            try { result.add(futures.get(i).get()); }
            catch (ExecutionException ex) { result.add(events.get(i)); System.err.println("Sample processing failed"); }
        }
        return result;
    }
    public void close() { pool.shutdownNow(); }
}
