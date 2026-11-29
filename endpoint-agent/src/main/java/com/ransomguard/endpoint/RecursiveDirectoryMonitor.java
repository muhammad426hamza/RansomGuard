package com.ransomguard.endpoint;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Map;
import static java.nio.file.StandardWatchEventKinds.*;

public final class RecursiveDirectoryMonitor implements DirectoryMonitor {
    private record State(long size, java.nio.file.attribute.FileTime modified, Object key) {}
    private final Path root;
    private final FileEventCollector collector;
    private final WatchServiceManager watches;
    private Map<Path, State> known = new HashMap<>();
    private boolean rescan;
    public RecursiveDirectoryMonitor(Path root, FileEventCollector collector) throws IOException {
        this.root = root; this.collector = collector;
        watches = new WatchServiceManager();
        try { known = scan(); } catch (IOException ex) { watches.close(); throw ex; }
    }
    private State state(BasicFileAttributes a) {
        return new State(a.size(), a.lastModifiedTime(), a.fileKey());
    }
    private Map<Path, State> scan() throws IOException {
        Map<Path, State> result = new HashMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes a) throws IOException {
                if (!dir.toRealPath().startsWith(root)) return FileVisitResult.SKIP_SUBTREE;
                watches.register(dir);
                return FileVisitResult.CONTINUE;
            }
            public FileVisitResult visitFile(Path file, BasicFileAttributes a) {
                if (a.isRegularFile()) result.put(file, state(a));
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }
    // No synthetic deletions are emitted if a scan fails partway through.
    void reconcile() throws IOException, InterruptedException {
        Map<Path, State> current = scan();
        for (var entry : known.entrySet()) {
            if (!current.containsKey(entry.getKey()))
                collector.record(entry.getKey(), "FILE_DELETED", entry.getValue().size(), "rescan");
        }
        for (var entry : current.entrySet()) {
            State old = known.get(entry.getKey());
            if (old == null || !old.equals(entry.getValue()))
                collector.record(entry.getKey(), old == null ? "FILE_CREATED" : "FILE_MODIFIED",
                        entry.getValue().size(), "rescan");
        }
        known = current;
    }
    public void run() throws InterruptedException {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                if (rescan) {
                    try { reconcile(); rescan = false; }
                    catch (IOException ex) { System.err.println("Rescan failed; will retry: " + ex.getMessage()); Thread.sleep(1000); }
                }
                WatchKey key = watches.poll(500);
                if (key == null) continue;
                Path dir = watches.directory(key);
                for (WatchEvent<?> event : key.pollEvents()) {
                    if (event.kind() == OVERFLOW || dir == null) { rescan = true; continue; }
                    Path path = dir.resolve((Path) event.context()).normalize();
                    if (!path.startsWith(root)) continue;
                    if (event.kind() == ENTRY_DELETE) {
                        State old = known.remove(path);
                        if (old != null) collector.record(path, "FILE_DELETED", old.size(), "watch");
                        else rescan = true;
                        continue;
                    }
                    try {
                        if (!path.getParent().toRealPath().startsWith(root)) continue;
                        BasicFileAttributes a = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (a.isDirectory()) { rescan = true; continue; }
                        if (!a.isRegularFile()) continue;
                        State old = known.put(path, state(a));
                        String type = event.kind() == ENTRY_CREATE ? "FILE_CREATED" : "FILE_MODIFIED";
                        collector.record(path, type, a.size(), "watch");
                    } catch (NoSuchFileException ex) {
                        // A short-lived file may vanish before attributes can be read.
                        if (event.kind() == ENTRY_CREATE) collector.record(path, "FILE_CREATED", null, "watch");
                        else collector.record(path, "FILE_MODIFIED", null, "watch");
                        rescan = true;
                    } catch (IOException ex) { rescan = true; System.err.println("Observation failed: " + ex.getMessage()); }
                }
                if (!key.reset()) { watches.remove(key); rescan = true; }
            }
        } catch (ClosedWatchServiceException ignored) { }
    }
    public void close() throws IOException { watches.close(); }
}
