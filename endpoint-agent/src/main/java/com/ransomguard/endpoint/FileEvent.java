package com.ransomguard.endpoint;

import java.time.Instant;
import java.util.UUID;

// Immutable observation. Unknown size is null, including unobserved deletions.
public record FileEvent(String eventId, String relativePath, String eventType,
                        Instant observedAt, Long sizeBytes, boolean isCanary,
                        String source, String sampleBase64) {
    public static FileEvent create(String path, String type, Long size, String source) {
        return new FileEvent(UUID.randomUUID().toString(), path, type, Instant.now(), size,
                path != null && path.startsWith("canaries/"), source, null);
    }
    public FileEvent withSample(String sample) {
        return new FileEvent(eventId, relativePath, eventType, observedAt, sizeBytes,
                isCanary, source, sample);
    }
}
