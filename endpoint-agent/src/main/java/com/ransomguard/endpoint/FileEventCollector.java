package com.ransomguard.endpoint;

import java.nio.file.Path;

public final class FileEventCollector {
    private final Path root;
    private final EventProcessingQueue queue;
    public FileEventCollector(Path root, EventProcessingQueue queue) {
        this.root = root; this.queue = queue;
    }
    public void record(Path path, String type, Long size, String source) throws InterruptedException {
        if (!path.startsWith(root) || path.equals(root)) return;
        String relative = root.relativize(path).toString().replace(java.io.File.separatorChar, '/');
        if (relative.length() > 4096) {
            System.err.println("Skipped path exceeding server limit: " + relative.length());
            return;
        }
        queue.put(FileEvent.create(relative, type, size, source));
    }
}
