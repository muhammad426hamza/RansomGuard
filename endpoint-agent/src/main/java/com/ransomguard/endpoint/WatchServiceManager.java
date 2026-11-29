package com.ransomguard.endpoint;

import java.io.IOException;
import java.nio.file.*;
import java.util.HashMap;
import java.util.Map;
import static java.nio.file.StandardWatchEventKinds.*;

public final class WatchServiceManager implements AutoCloseable {
    private final WatchService service = FileSystems.getDefault().newWatchService();
    private final Map<WatchKey, Path> directories = new HashMap<>();
    public WatchServiceManager() throws IOException { }
    public void register(Path directory) throws IOException {
        WatchKey key = directory.register(service, ENTRY_CREATE, ENTRY_MODIFY, ENTRY_DELETE);
        directories.put(key, directory);
    }
    public WatchKey poll(long millis) throws InterruptedException {
        return service.poll(millis, java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    public Path directory(WatchKey key) { return directories.get(key); }
    public void remove(WatchKey key) { directories.remove(key); }
    public void close() throws IOException { service.close(); }
}
