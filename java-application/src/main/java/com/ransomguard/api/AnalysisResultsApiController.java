package com.ransomguard.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskResult;
import com.ransomguard.analysis.AnalysisTaskService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;

/** Read-only result listing that deliberately omits task inputs and their sample bytes. */
@RestController
@RequestMapping(path = "/api/v1/analysis-results", produces = MediaType.APPLICATION_JSON_VALUE)
public final class AnalysisResultsApiController {
    private final AnalysisTaskService taskService;
    private final ObjectMapper objectMapper;

    public AnalysisResultsApiController(AnalysisTaskService taskService, ObjectMapper objectMapper) {
        this.taskService = taskService;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public PageResponse<AnalysisTaskResultResponse> list(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) throws SQLException {
        String sessionId = taskService.activeSessionId();
        List<AnalysisTaskResultResponse> items = taskService.recentResults(sessionId, limit, offset).stream()
                .map(this::toResponse)
                .toList();
        return PageResponse.of(items, limit, offset, taskService.countResults(sessionId));
    }

    private AnalysisTaskResultResponse toResponse(AnalysisTaskResult result) {
        try {
            return AnalysisTaskResultResponse.from(result, objectMapper.readTree(result.resultJson()));
        } catch (IOException exception) {
            throw new IllegalStateException("Stored analysis result JSON is invalid", exception);
        }
    }
}
