package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.database.EventRepository;
import com.ransomguard.event.EventValidator;
import com.ransomguard.server.TcpServer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.annotation.DirtiesContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestApiIntegrationTest {
    private static final Path DATABASE_DIRECTORY = createDatabaseDirectory();

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TcpServer tcpServer;

    @DynamicPropertySource
    static void configureIsolatedServices(DynamicPropertyRegistry registry) {
        registry.add("ransomguard.db.path", () -> DATABASE_DIRECTORY.resolve("api-integration.db").toString());
        registry.add("ransomguard.tcp.port", () -> "0");
        registry.add("server.address", () -> "127.0.0.1");
    }

    @BeforeAll
    void seedBenignEvents() throws Exception {
        String batch = """
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"API-TEST-01",
                 "batchId":"API-TEST-BATCH-01","generatedAt":"2026-11-21T12:00:00Z",
                 "events":[
                   {"eventType":"FILE_CREATED","occurredAt":"2026-11-21T11:59:00Z","filePath":"C:/demo/a.txt"},
                   {"eventType":"FILE_MODIFIED","occurredAt":"2026-11-21T12:00:00Z",
                    "filePath":"C:/demo/b.txt","sampleBase64":"U2FtcGxl"}
                 ]}
                """;
        eventRepository.persist(new EventValidator().validate(batch));
    }

    @AfterAll
    static void removeIsolatedDatabase() throws IOException {
        if (Files.exists(DATABASE_DIRECTORY)) {
            try (var paths = Files.walk(DATABASE_DIRECTORY)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void servesHealthEndpointsEventsAndOnlyPersistedAlerts() throws Exception {
        assertTrue(tcpServer.isRunning(), "TCP listener should run independently with the HTTP server");

        ResponseEntity<JsonNode> health = get("/api/v1/health");
        assertEquals(HttpStatus.OK, health.getStatusCode());
        assertEquals("UP", health.getBody().path("status").asText());
        assertEquals("UP", health.getBody().path("database").asText());

        ResponseEntity<JsonNode> endpoints = get("/api/v1/endpoints?limit=10&offset=0");
        assertEquals(HttpStatus.OK, endpoints.getStatusCode());
        assertEquals(1, endpoints.getBody().path("pagination").path("total").asInt());
        assertEquals("API-TEST-01", endpoints.getBody().path("items").get(0).path("agentId").asText());

        ResponseEntity<JsonNode> firstEventPage = get("/api/v1/events?limit=1&offset=0");
        assertEquals(HttpStatus.OK, firstEventPage.getStatusCode());
        assertEquals(2, firstEventPage.getBody().path("pagination").path("total").asInt());
        assertTrue(firstEventPage.getBody().path("pagination").path("hasMore").asBoolean());
        assertEquals(1, firstEventPage.getBody().path("items").size());

        ResponseEntity<JsonNode> secondEventPage = get("/api/v1/events?limit=1&offset=1");
        assertEquals(HttpStatus.OK, secondEventPage.getStatusCode());
        assertEquals(1, secondEventPage.getBody().path("items").size());
        assertFalse(secondEventPage.getBody().path("pagination").path("hasMore").asBoolean());
        JsonNode publicEvent = secondEventPage.getBody().path("items").get(0);
        JsonNode publicPayload = objectMapper.readTree(publicEvent.path("payloadJson").asText());
        assertFalse(publicPayload.has("sampleBase64"),
                "event listing must retain metadata without disclosing endpoint sample bytes");

        ResponseEntity<JsonNode> alerts = get("/api/v1/alerts");
        assertEquals(HttpStatus.OK, alerts.getStatusCode());
        assertEquals(0, alerts.getBody().path("pagination").path("total").asInt());
        assertEquals(0, alerts.getBody().path("items").size());
    }

    @Test
    void returnsConsistentClientErrorsForInvalidPaginationMethodsAndRoutes() {
        ResponseEntity<JsonNode> invalidLimit = get("/api/v1/events?limit=1001");
        assertEquals(HttpStatus.BAD_REQUEST, invalidLimit.getStatusCode());
        assertEquals("INVALID_PARAMETER", invalidLimit.getBody().path("error").path("code").asText());

        ResponseEntity<JsonNode> invalidInteger = get("/api/v1/events?offset=abc");
        assertEquals(HttpStatus.BAD_REQUEST, invalidInteger.getStatusCode());
        assertEquals("INVALID_PARAMETER", invalidInteger.getBody().path("error").path("code").asText());

        ResponseEntity<JsonNode> wrongMethod = restTemplate.postForEntity(url("/api/v1/events"), null,
                JsonNode.class);
        assertEquals(HttpStatus.METHOD_NOT_ALLOWED, wrongMethod.getStatusCode());
        assertEquals("METHOD_NOT_ALLOWED", wrongMethod.getBody().path("error").path("code").asText());

        ResponseEntity<JsonNode> missingRoute = get("/api/v1/not-a-route");
        assertEquals(HttpStatus.NOT_FOUND, missingRoute.getStatusCode());
        assertEquals("NOT_FOUND", missingRoute.getBody().path("error").path("code").asText());
    }

    private ResponseEntity<JsonNode> get(String path) {
        return restTemplate.getForEntity(url(path), JsonNode.class);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private static Path createDatabaseDirectory() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"),
                "ransomguard-api-it-" + UUID.randomUUID());
        try {
            return Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
}
