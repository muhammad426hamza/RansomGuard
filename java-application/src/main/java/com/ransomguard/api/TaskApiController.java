package com.ransomguard.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskAttemptRecord;
import com.ransomguard.analysis.AnalysisTaskRecord;
import com.ransomguard.analysis.AnalysisTaskResult;
import com.ransomguard.analysis.AnalysisTaskService;
import com.ransomguard.analysis.AnalysisTaskStatus;
import com.ransomguard.analysis.TaskNotFoundException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Locale;

@RestController
@RequestMapping(path = "/api/v1/tasks", produces = MediaType.APPLICATION_JSON_VALUE)
public final class TaskApiController {
    private final AnalysisTaskService taskService;
    private final ObjectMapper objectMapper;

    public TaskApiController(AnalysisTaskService taskService, ObjectMapper objectMapper) {
        this.taskService = taskService;
        this.objectMapper = objectMapper;
    }

    @GetMapping
    public PageResponse<AnalysisTaskResponse> list(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset,
            @RequestParam(name = "status", required = false) String statusValue) throws SQLException {
        AnalysisTaskStatus status = parseStatus(statusValue);
        String sessionId = taskService.activeSessionId();
        List<AnalysisTaskResponse> tasks = taskService.list(sessionId, statusValue, limit, offset).stream()
                .map(AnalysisTaskResponse::from)
                .toList();
        long total = taskService.count(sessionId, status);
        return PageResponse.of(tasks, limit, offset, total);
    }

    @GetMapping("/{taskId}")
    public AnalysisTaskResponse get(@PathVariable("taskId") String taskId) throws SQLException {
        return AnalysisTaskResponse.from(findTask(taskId));
    }

    @GetMapping("/{taskId}/attempts")
    public List<AnalysisTaskAttemptRecord> attempts(@PathVariable("taskId") String taskId) throws SQLException {
        findTask(taskId);
        return taskService.attempts(taskId);
    }

    @GetMapping("/{taskId}/result")
    public AnalysisTaskResultResponse result(@PathVariable("taskId") String taskId) throws SQLException {
        findTask(taskId);
        Optional<AnalysisTaskResult> result = taskService.result(taskId);
        if (result.isEmpty()) {
            throw new TaskNotFoundException(taskId + "/result");
        }
        try {
            AnalysisTaskResult value = result.get();
            return AnalysisTaskResultResponse.from(value, objectMapper.readTree(value.resultJson()));
        } catch (IOException exception) {
            throw new SQLException("Stored result JSON is invalid", exception);
        }
    }

    private AnalysisTaskStatus parseStatus(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return AnalysisTaskStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("status must be PENDING, ASSIGNED, RUNNING, COMPLETED, or FAILED");
        }
    }

    private AnalysisTaskRecord findTask(String taskId) throws SQLException {
        return taskService.find(taskId).orElseThrow(() -> new TaskNotFoundException(taskId));
    }
}
