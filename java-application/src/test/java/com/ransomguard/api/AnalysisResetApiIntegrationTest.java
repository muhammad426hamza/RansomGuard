package com.ransomguard.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskRepository;
import com.ransomguard.database.AnalysisSessionRepository;
import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.event.EventValidator;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.Comparator;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {"server.address=127.0.0.1", "ransomguard.tcp.port=0",
                "ransomguard.admin.username=reset-admin", "ransomguard.admin.password=reset-test-secret",
                "ransomguard.workers.sweep-interval-ms=60000", "ransomguard.workers.heartbeat-timeout=10m"})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AnalysisResetApiIntegrationTest {
    private static final Path DATABASE_DIRECTORY = createDatabaseDirectory();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AnalysisSessionRepository sessionRepository;

    @Autowired
    private DatabaseManager databaseManager;

    @Autowired
    private EventRepository eventRepository;

    @Autowired
    private EndpointRepository endpointRepository;

    @Autowired
    private AnalysisTaskRepository taskRepository;

    @DynamicPropertySource
    static void configureIsolatedDatabase(DynamicPropertyRegistry registry) {
        registry.add("ransomguard.db.path", () -> DATABASE_DIRECTORY.resolve("reset-api.db").toString());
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

    @AfterEach
    void finishAnyQueuedTestTask() throws Exception {
        try (Connection connection = databaseManager.openConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE analysis_tasks SET status = 'FAILED', assigned_worker_id = NULL
                     WHERE status IN ('PENDING', 'ASSIGNED', 'RUNNING')
                     """)) {
            statement.executeUpdate();
        }
    }

    @Test
    void rejectsAnonymousAndCsrflessResetRequests() throws Exception {
        CsrfToken csrf = csrfToken(null);
        mockMvc.perform(post("/api/v1/analysis/reset"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/analysis/reset")
                        .cookie(csrf.cookie())
                        .header(csrf.headerName(), csrf.token()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void authenticatedSessionCanResetRepeatedlyWithCsrfProtection() throws Exception {
        AdminSession admin = login();
        String previousSession = sessionRepository.activeSessionId();

        ResultActions first = reset(admin);
        first.andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value("RESET"))
                .andExpect(jsonPath("$.previousEvidencePreserved").value(true));
        String firstNewSession = objectMapper.readTree(first.andReturn().getResponse().getContentAsByteArray())
                .path("activeSessionId").asText();
        assertNotEquals(previousSession, firstNewSession);

        AdminSession refreshed = refreshCsrf(admin.session());
        ResultActions repeated = reset(refreshed);
        repeated.andExpect(status().isOk())
                .andExpect(jsonPath("$.previousSessionId").value(firstNewSession))
                .andExpect(jsonPath("$.previousEvidencePreserved").value(true));
    }

    @Test
    void returnsConflictAndExplanationWhenTasksArePending() throws Exception {
        String taskId = "task-reset-conflict";
        eventRepository.persist(new EventValidator().validate("""
                {"schemaVersion":1,"messageType":"EVENT_BATCH","agentId":"PC-RESET-API",
                 "batchId":"batch-reset-conflict","generatedAt":"2026-12-08T12:00:00Z",
                 "events":[{"eventType":"FILE_CREATED","filePath":"C:/safe-test/fixture.txt"}]}
                """), (connection, message, sessionId) -> taskRepository.createForBatch(connection, taskId,
                message.agentId(), message.batchId(), "{}", 3, java.time.Instant.now(), sessionId));
        assertNotNull(taskRepository.findById(taskId).orElse(null));

        ResultActions response = reset(login());
        response.andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("ANALYSIS_RESET_BLOCKED"))
                .andExpect(jsonPath("$.error.message").value(
                        org.hamcrest.Matchers.containsString("1 pending")));
    }

    private AdminSession login() throws Exception {
        CsrfToken token = csrfToken(null);
        MvcResult login = mockMvc.perform(post("/api/v1/admin/login")
                        .cookie(token.cookie())
                        .header(token.headerName(), token.token())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("username", "reset-admin")
                        .param("password", "reset-test-secret"))
                .andExpect(status().isNoContent())
                .andReturn();
        MockHttpSession session = (MockHttpSession) login.getRequest().getSession(false);
        assertNotNull(session, "successful login must establish a server-side HTTP session");
        return refreshCsrf(session);
    }

    private AdminSession refreshCsrf(MockHttpSession session) throws Exception {
        CsrfToken token = csrfToken(session);
        return new AdminSession(session, token);
    }

    private CsrfToken csrfToken(MockHttpSession session) throws Exception {
        var request = get("/api/v1/admin/csrf");
        if (session != null) request.session(session);
        MvcResult result = mockMvc.perform(request)
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsByteArray());
        Cookie cookie = result.getResponse().getCookie("XSRF-TOKEN");
        assertNotNull(cookie, "CSRF endpoint must set a browser-readable CSRF cookie");
        return new CsrfToken(body.path("headerName").asText(), body.path("token").asText(), cookie);
    }

    private ResultActions reset(AdminSession admin) throws Exception {
        return mockMvc.perform(post("/api/v1/analysis/reset")
                .session(admin.session())
                .cookie(admin.csrf().cookie())
                .header(admin.csrf().headerName(), admin.csrf().token()));
    }

    private static Path createDatabaseDirectory() {
        Path directory = Path.of(System.getProperty("java.io.tmpdir"),
                "ransomguard-reset-api-it-" + UUID.randomUUID());
        try {
            return Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private record CsrfToken(String headerName, String token, Cookie cookie) {
    }

    private record AdminSession(MockHttpSession session, CsrfToken csrf) {
    }
}
