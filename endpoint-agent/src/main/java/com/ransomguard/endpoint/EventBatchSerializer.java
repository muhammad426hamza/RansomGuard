package com.ransomguard.endpoint;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.nio.charset.StandardCharsets;

public final class EventBatchSerializer {
    private final ObjectMapper json = new ObjectMapper();
    public record Batch(String agentId, String batchId, int count, String line) {}
    public Batch serialize(String agentId, List<FileEvent> events) throws IOException {
        String id = "BATCH-" + UUID.randomUUID();
        List<Map<String,Object>> rows = new ArrayList<>();
        for (FileEvent e : events) {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("eventId", e.eventId()); row.put("eventType", e.eventType());
            row.put("occurredAt", e.observedAt().toString()); row.put("observedAt", e.observedAt().toString());
            if (e.relativePath() != null) { row.put("filePath", e.relativePath()); row.put("relativePath", e.relativePath()); }
            row.put("sizeBytes", e.sizeBytes()); row.put("isCanary", e.isCanary()); row.put("source", e.source());
            if (e.sampleBase64() != null && !e.eventType().equals("FILE_DELETED")) row.put("sampleBase64", e.sampleBase64());
            rows.add(row);
        }
        String line = json.writeValueAsString(Map.of("schemaVersion",1,"messageType","EVENT_BATCH",
                "agentId",agentId,"batchId",id,"generatedAt",Instant.now().toString(),"events",rows));
        if (line.getBytes(StandardCharsets.UTF_8).length > 1_048_576) throw new IOException("Batch exceeds server frame limit");
        return new Batch(agentId,id,events.size(),line);
    }
}
