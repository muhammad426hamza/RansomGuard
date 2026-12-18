package com.ransomguard.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.database.AlertRepository;
import com.ransomguard.database.AnalysisSessionRepository;
import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.database.StoredAlert;
import com.ransomguard.database.StoredEndpoint;
import com.ransomguard.database.StoredEvent;
import com.ransomguard.server.TcpServer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;
import java.util.List;
import java.io.IOException;

@RestController
@RequestMapping(path = "/api/v1", produces = MediaType.APPLICATION_JSON_VALUE)
public final class RestApiController {
    private final DatabaseManager databaseManager;
    private final EndpointRepository endpointRepository;
    private final EventRepository eventRepository;
    private final AlertRepository alertRepository;
    private final AnalysisSessionRepository sessionRepository;
    private final TcpServer tcpServer;
    private final ObjectMapper objectMapper;

    public RestApiController(DatabaseManager databaseManager,
                             EndpointRepository endpointRepository,
                             EventRepository eventRepository,
                             AlertRepository alertRepository,
                             AnalysisSessionRepository sessionRepository,
                             TcpServer tcpServer,
                             ObjectMapper objectMapper) {
        this.databaseManager = databaseManager;
        this.endpointRepository = endpointRepository;
        this.eventRepository = eventRepository;
        this.alertRepository = alertRepository;
        this.sessionRepository = sessionRepository;
        this.tcpServer = tcpServer;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/health")
    public ResponseEntity<HealthResponse> health() {
        boolean databaseReady = databaseManager.isHealthy();
        boolean tcpReady = tcpServer.isRunning();
        HealthResponse health = new HealthResponse(databaseReady && tcpReady ? "UP" : "DOWN",
                databaseReady ? "UP" : "DOWN", tcpReady ? "UP" : "DOWN",
                databaseReady ? "UP" : "DOWN", databaseReady ? "UP" : "DOWN");
        if (databaseReady && tcpReady) {
            return ResponseEntity.ok(health);
        }
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(health);
    }

    @GetMapping("/endpoints")
    public PageResponse<StoredEndpoint> endpoints(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) throws SQLException {
        PaginationRequest page = new PaginationRequest(limit, offset);
        List<StoredEndpoint> items = endpointRepository.findAll(page.limit(), page.offset());
        return PageResponse.of(items, page.limit(), page.offset(), endpointRepository.count());
    }

    @GetMapping("/events")
    public PageResponse<StoredEventResponse> events(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) throws SQLException {
        PaginationRequest page = new PaginationRequest(limit, offset);
        String sessionId = sessionRepository.activeSessionId();
        List<StoredEventResponse> items;
        try {
            items = eventRepository.findRecent(sessionId, page.limit(), page.offset()).stream()
                    .map(event -> {
                        try {
                            return StoredEventResponse.from(event, objectMapper);
                        } catch (IOException exception) {
                            throw new InvalidStoredEventException(exception);
                        }
                    })
                    .toList();
        } catch (InvalidStoredEventException exception) {
            throw new SQLException("Stored event payload could not be serialized", exception.getCause());
        }
        return PageResponse.of(items, page.limit(), page.offset(), eventRepository.count(sessionId));
    }

    @GetMapping("/alerts")
    public PageResponse<StoredAlert> alerts(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) throws SQLException {
        PaginationRequest page = new PaginationRequest(limit, offset);
        String sessionId = sessionRepository.activeSessionId();
        List<StoredAlert> items = alertRepository.findRecent(sessionId, page.limit(), page.offset());
        return PageResponse.of(items, page.limit(), page.offset(), alertRepository.count(sessionId));
    }

    private static final class InvalidStoredEventException extends RuntimeException {
        private InvalidStoredEventException(IOException cause) {
            super(cause);
        }
    }
}
