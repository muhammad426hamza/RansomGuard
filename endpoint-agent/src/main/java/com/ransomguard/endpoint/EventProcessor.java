package com.ransomguard.endpoint;

import java.io.IOException;
import java.nio.file.*;
import java.util.Base64;
import java.util.concurrent.Callable;

public final class EventProcessor implements Callable<FileEvent> {
    private final Path root;
    private final FileEvent event;
    private final int sampleLimit;
    public EventProcessor(Path root, FileEvent event, int sampleLimit) {
        this.root = root; this.event = event; this.sampleLimit = sampleLimit;
    }
    public FileEvent call() {
        // File samples are disabled by default; opt in only for synthetic lab files.
        if (sampleLimit == 0 || event.relativePath() == null || event.eventType().equals("FILE_DELETED")) return event;
        Path path = root.resolve(event.relativePath()).normalize();
        try {
            if (!path.startsWith(root) || !path.toRealPath().startsWith(root)
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return event;
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                return event.withSample(Base64.getEncoder().encodeToString(stream.readNBytes(sampleLimit)));
            }
        } catch (IOException ex) { return event; }
    }
}
