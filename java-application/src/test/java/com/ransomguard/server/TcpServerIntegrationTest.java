package com.ransomguard.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.database.PersistentEventHandler;
import com.ransomguard.event.EventProcessor;
import com.ransomguard.event.EventValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpServerIntegrationTest {
    @TempDir
    Path temporaryDirectory;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DatabaseManager databaseManager;
    private EndpointRepository endpointRepository;
    private EventRepository eventRepository;
    private TcpServer tcpServer;
    private Thread serverThread;
    private AtomicReference<IOException> startupFailure;

    @BeforeEach
    void startServer() throws Exception {
        databaseManager = new DatabaseManager(temporaryDirectory.resolve("tcp-test.db"));
        endpointRepository = new EndpointRepository(databaseManager);
        eventRepository = new EventRepository(databaseManager, endpointRepository);
        EventProcessor processor = new EventProcessor(new EventValidator(),
                new PersistentEventHandler(eventRepository));
        tcpServer = new TcpServer(0, processor, 2, 4, 750);
        startupFailure = new AtomicReference<>();
        serverThread = new Thread(() -> {
            try {
                tcpServer.start();
            } catch (IOException exception) {
                startupFailure.set(exception);
            }
        }, "tcp-server-test");
        serverThread.start();

        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!tcpServer.isRunning() && System.nanoTime() < deadline) {
            if (startupFailure.get() != null) throw startupFailure.get();
            Thread.sleep(10);
        }
        assertTrue(tcpServer.isRunning(), "server should bind its ephemeral port");
    }

    @AfterEach
    void stopServer() throws InterruptedException {
        tcpServer.stop();
        serverThread.join(3_000);
        assertFalse(serverThread.isAlive(), "server should stop cleanly");
    }

    @Test
    void acknowledgesLegacyAndVersionedMessagesOnlyAfterPersistence() throws Exception {
        JsonNode legacyAck = exchange("{\"agentId\":\"PC-01\",\"event\":\"ENDPOINT_CONNECTED\"}");
        assertEquals("ACK", legacyAck.get("status").asText());
        assertEquals(1, legacyAck.get("acceptedEvents").asInt());
        assertEquals(1, eventRepository.count());

        JsonNode batchAck = exchange("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"TCP-BATCH-1","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED","filePath":"C:/safe/a.txt"},
                           {"eventType":"FILE_MODIFIED","filePath":"C:/safe/b.txt"}]}
                """);
        assertEquals("ACK", batchAck.get("status").asText(), batchAck.toString());
        assertEquals(2, batchAck.get("acceptedEvents").asInt());
        assertEquals("TCP-BATCH-1", batchAck.get("batchId").asText());
        assertEquals(3, eventRepository.count());
        assertEquals("CONNECTED", endpointRepository.findAll(10, 0).getFirst().status());
    }

    @Test
    void returnsValidationErrorWithoutPersistingInvalidMessages() throws Exception {
        JsonNode error = exchange("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-01",
                 "batchId":"BAD-1","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[{"eventType":"UNKNOWN_EVENT"}]}
                """);

        assertEquals("ERROR", error.get("status").asText());
        assertEquals("VALIDATION_ERROR", error.get("code").asText());
        assertEquals(0, eventRepository.count());
    }

    @Test
    void rejectsOversizedFramesAndClosesIdleClientsAfterTimeout() throws Exception {
        try (Socket socket = connect();
             BufferedReader reader = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8))) {
            byte[] oversizedFrame = new byte[EventValidator.MAX_MESSAGE_BYTES + 1];
            Arrays.fill(oversizedFrame, (byte) 'x');
            socket.getOutputStream().write(oversizedFrame);
            socket.getOutputStream().flush();
            JsonNode error = objectMapper.readTree(reader.readLine());
            assertEquals("MESSAGE_TOO_LARGE", error.get("code").asText());
        }

        try (Socket socket = connect()) {
            socket.setSoTimeout(3_000);
            assertEquals(-1, socket.getInputStream().read(), "idle client should be closed after the server timeout");
        }
    }

    @Test
    void stopClosesListenerAndTerminatesAcceptLoop() throws Exception {
        tcpServer.stop();
        serverThread.join(2_000);

        assertFalse(tcpServer.isRunning());
        assertFalse(serverThread.isAlive());
    }

    private JsonNode exchange(String message) throws IOException {
        try (Socket socket = connect();
             BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                     socket.getOutputStream(), StandardCharsets.UTF_8));
             BufferedReader reader = new BufferedReader(new InputStreamReader(
                     socket.getInputStream(), StandardCharsets.UTF_8))) {
            writer.write(objectMapper.readTree(message.strip()).toString());
            writer.newLine();
            writer.flush();
            return objectMapper.readTree(reader.readLine());
        }
    }

    private Socket connect() throws IOException {
        Socket socket = new Socket();
        socket.connect(new java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), tcpServer.getBoundPort()), 2_000);
        socket.setSoTimeout(3_000);
        return socket;
    }
}
