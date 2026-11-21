package com.ransomguard.client;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Small local demonstration client. The default mode preserves the original hello message. */
public class EndpointClient {
    private static final String SERVER_HOST = "127.0.0.1";
    private static final int SERVER_PORT = 5050;
    private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final int READ_TIMEOUT_MILLIS = 35_000;
    private static final String AGENT_ID = "PC-01";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    public static void main(String[] args) {
        boolean sendBatch = args.length > 0 && "--batch".equals(args[0]);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(SERVER_HOST, SERVER_PORT), CONNECT_TIMEOUT_MILLIS);
            socket.setSoTimeout(READ_TIMEOUT_MILLIS);
            try (BufferedWriter writer = new BufferedWriter(
                         new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                String message = sendBatch ? createDemoBatch() : createLegacyHello();
                writer.write(message);
                writer.newLine();
                writer.flush();
                System.out.println("Connected to RansomGuard Master Server");
                System.out.println("Event sent successfully: " + message);

                String acknowledgement = reader.readLine();
                if (acknowledgement == null) {
                    throw new IOException("Master Server closed the connection before acknowledging persistence");
                }
                System.out.println("Master Server response: " + acknowledgement);
            }
        } catch (Exception exception) {
            System.err.println("Connection failed: " + exception.getMessage());
        }
    }

    private static String createLegacyHello() {
        return "{\"agentId\":\"" + AGENT_ID + "\",\"event\":\"ENDPOINT_CONNECTED\"}";
    }

    private static String createDemoBatch() throws IOException {
        Map<String, Object> event = Map.of(
                "eventType", "FILE_MODIFIED",
                "occurredAt", Instant.now().toString(),
                "filePath", "C:/RansomGuard-Demo/example.txt",
                "source", "synthetic-demo");
        Map<String, Object> batch = Map.of(
                "schemaVersion", 1,
                "messageType", "EVENT_BATCH",
                "agentId", AGENT_ID,
                "batchId", "BATCH-" + UUID.randomUUID(),
                "generatedAt", Instant.now().toString(),
                "events", List.of(event));
        return OBJECT_MAPPER.writeValueAsString(batch);
    }
}
