package com.ransomguard.endpoint;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Dependency-free Java 21 smoke test; also useful without Maven. */
public class MonitorSmokeTest {
    private static void check(boolean yes, String message) { if (!yes) throw new AssertionError(message); }
    private static FileEvent await(EventProcessingQueue queue, String path, String type) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            FileEvent e = queue.poll(100);
            if (e != null && path.equals(e.relativePath()) && type.equals(e.eventType())) return e;
        }
        throw new AssertionError("Missing " + type + " " + path);
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("rg-smoke-").toRealPath();
        try {
            Path sub = Files.createDirectories(root.resolve("nested"));
            EventProcessingQueue queue = new EventProcessingQueue(64);
            FileEventCollector collector = new FileEventCollector(root, queue);
            try (RecursiveDirectoryMonitor monitor = new RecursiveDirectoryMonitor(root,collector)) {
                Thread watch = new Thread(() -> { try { monitor.run(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); } });
                watch.start();
                try {
                    Path file = sub.resolve("demo.txt");
                    Files.writeString(file,"one");
                    await(queue,"nested/demo.txt","FILE_CREATED");
                    // Drain possible initial MODIFY before observing a fresh change.
                    while (queue.poll(100) != null) { }
                    Files.writeString(file,"longer content");
                    FileEvent modified = await(queue,"nested/demo.txt","FILE_MODIFIED");
                    check(modified.sizeBytes()!=null && modified.sizeBytes()>0,"Size captured");
                    Files.delete(file);
                    await(queue,"nested/demo.txt","FILE_DELETED");
                    Path dynamic = Files.createDirectory(root.resolve("new-folder"));
                    Files.writeString(dynamic.resolve("new.txt"),"new");
                    await(queue,"new-folder/new.txt","FILE_CREATED");
                } finally { watch.interrupt(); monitor.close(); watch.join(2000); }
                check(!watch.isAlive(),"Monitor stops");
            }
            EventProcessingQueue rescanQueue = new EventProcessingQueue(64);
            try (RecursiveDirectoryMonitor monitor = new RecursiveDirectoryMonitor(root,new FileEventCollector(root,rescanQueue))) {
                Path file = root.resolve("rescan.txt");
                Files.writeString(file,"scan"); monitor.reconcile();
                check(await(rescanQueue,"rescan.txt","FILE_CREATED").source().equals("rescan"),"Rescan source");
                Files.delete(file); monitor.reconcile(); await(rescanQueue,"rescan.txt","FILE_DELETED");
            }
            Path sample = root.resolve("sample.txt"); Files.writeString(sample,"abcdefghijklmnop");
            FileEvent one = FileEvent.create("sample.txt","FILE_MODIFIED",16L,"watch");
            FileEvent two = FileEvent.create("sample.txt","FILE_DELETED",16L,"watch");
            try (ParallelEventManager pool = new ParallelEventManager(root,4,4)) {
                var result = pool.process(List.of(one,two));
                check(result.get(0).eventId().equals(one.eventId()),"Order preserved");
                check(Base64.getDecoder().decode(result.get(0).sampleBase64()).length==4,"Sample bounded");
                check(result.get(1).sampleBase64()==null,"Deletion carries no sample");
            }
            try (ParallelEventManager pool = new ParallelEventManager(root,2,0)) {
                check(pool.process(List.of(one)).getFirst().sampleBase64()==null,"Samples disabled");
            }
            EventProcessingQueue bounded = new EventProcessingQueue(1); bounded.put(one);
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                Future<?> pending = worker.submit(() -> { bounded.put(two); return null; });
                Thread.sleep(100); check(!pending.isDone(),"Backpressure blocks producer");
                check(bounded.poll(10).equals(one),"Queue preserves order");
                pending.get(2,TimeUnit.SECONDS); check(bounded.poll(10).equals(two),"No dropped queued event");
            } finally { worker.shutdownNow(); }
            System.out.println("PASS: recursive create/modify/delete, new directory, rescan reconciliation, bounded sampling, ordered processing, backpressure");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
