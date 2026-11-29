package com.ransomguard.endpoint;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ProtocolTest {
    @Test void serverCompatibleFieldsAndNoDeleteSample() throws Exception {
        var event = FileEvent.create("nested/test.txt","FILE_DELETED",5L,"watch").withSample("abc");
        var batch = new EventBatchSerializer().serialize("PC-01",List.of(event));
        var json = new ObjectMapper().readTree(batch.line());
        assertEquals(1,json.path("schemaVersion").asInt());
        var row = json.path("events").get(0);
        assertEquals("FILE_DELETED",row.path("eventType").asText());
        assertEquals("nested/test.txt",row.path("filePath").asText());
        assertEquals(event.observedAt().toString(),row.path("occurredAt").asText());
        assertFalse(row.has("sampleBase64"));
        assertFalse(batch.line().contains("\n"));
    }
    @Test void retrySendsIdenticalBatchAfterLostAck() throws Exception {
        try (ServerSocket server = new ServerSocket(0,2,InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(6000);
            var batch = new EventBatchSerializer().serialize("PC-01",List.of(FileEvent.create("demo.txt","FILE_CREATED",1L,"watch")));
            var cfg = new AgentConfig(Path.of("."),"PC-01","127.0.0.1",server.getLocalPort(),2,64,16,0,false);
            ExecutorService worker = Executors.newSingleThreadExecutor();
            try {
                Future<?> peer = worker.submit(() -> {
                    for (int i=0;i<2;i++) {
                        try (Socket socket=server.accept()) {
                            socket.setSoTimeout(4000);
                            var in = new BufferedReader(new InputStreamReader(socket.getInputStream(),StandardCharsets.UTF_8));
                            assertEquals(batch.line(),in.readLine());
                            if (i==1) {
                                String ack = new ObjectMapper().writeValueAsString(Map.of("status","ACK","schemaVersion",1,"agentId",batch.agentId(),"batchId",batch.batchId(),"acceptedEvents",batch.count()));
                                socket.getOutputStream().write((ack+"\n").getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    }
                    return null;
                });
                assertTimeoutPreemptively(java.time.Duration.ofSeconds(10),()->new SocketClient(cfg).send(batch));
                peer.get(2,TimeUnit.SECONDS);
            } finally { worker.shutdownNow(); }
        }
    }
}
