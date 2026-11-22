package com.ransomguard.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskRecord;
import com.ransomguard.analysis.AnalysisTaskResult;
import com.ransomguard.analysis.AnalysisTaskService;
import com.ransomguard.analysis.TaskFailureRequest;
import com.ransomguard.analysis.TaskResultRequest;
import com.ransomguard.analysis.TaskNotFoundException;
import com.ransomguard.analysis.TaskConflictException;
import com.ransomguard.worker.WorkerHeartbeatRequest;
import com.ransomguard.worker.WorkerNotFoundException;
import com.ransomguard.worker.WorkerRecord;
import com.ransomguard.worker.WorkerRegistry;
import com.ransomguard.worker.WorkerRegistrationRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;
import java.util.Optional;

@RestController
@RequestMapping(path = "/api/v1/workers", produces = MediaType.APPLICATION_JSON_VALUE)
public final class WorkerApiController {
    private final WorkerRegistry workerRegistry;
    private final AnalysisTaskService taskService;
    private final ObjectMapper objectMapper;

    public WorkerApiController(WorkerRegistry workerRegistry, AnalysisTaskService taskService,
                               ObjectMapper objectMapper) {
        this.workerRegistry = workerRegistry;
        this.taskService = taskService;
        this.objectMapper = objectMapper;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<WorkerRecord> register(@RequestBody WorkerRegistrationRequest request)
            throws SQLException {
        return ResponseEntity.status(HttpStatus.CREATED).body(workerRegistry.register(request));
    }

    @GetMapping
    public PageResponse<WorkerRecord> list(
            @RequestParam(name = "limit", defaultValue = "50") int limit,
            @RequestParam(name = "offset", defaultValue = "0") int offset) throws SQLException {
        return PageResponse.of(workerRegistry.list(limit, offset), limit, offset, workerRegistry.count());
    }

    @GetMapping("/{workerId}")
    public WorkerRecord get(@PathVariable("workerId") String workerId) throws SQLException {
        return workerRegistry.find(workerId).orElseThrow(() -> new WorkerNotFoundException(workerId));
    }

    @GetMapping("/{workerId}/status")
    public WorkerStatusResponse status(@PathVariable("workerId") String workerId) throws SQLException {
        WorkerRecord worker = workerRegistry.find(workerId)
                .orElseThrow(() -> new WorkerNotFoundException(workerId));
        return new WorkerStatusResponse(worker.workerId(), worker.status(), worker.lastHeartbeatAt());
    }

    @PostMapping(path = "/{workerId}/heartbeat", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WorkerRecord heartbeat(@PathVariable("workerId") String workerId,
                                  @RequestBody WorkerHeartbeatRequest request) throws SQLException {
        WorkerRecord worker = workerRegistry.heartbeat(workerId, request == null ? null : request.status());
        if (worker == null) {
            throw new WorkerNotFoundException(workerId);
        }
        return worker;
    }

    @PostMapping("/{workerId}/shutdown")
    public WorkerRecord shutdown(@PathVariable("workerId") String workerId) throws SQLException {
        WorkerRecord worker = workerRegistry.markOffline(workerId);
        if (worker == null) {
            throw new WorkerNotFoundException(workerId);
        }
        return worker;
    }

    @PostMapping("/{workerId}/tasks/claim")
    public TaskClaimResponse claim(@PathVariable("workerId") String workerId) throws SQLException {
        if (workerRegistry.find(workerId).isEmpty()) {
            throw new WorkerNotFoundException(workerId);
        }
        Optional<AnalysisTaskRecord> task = taskService.claimNext(workerId);
        return task.map(TaskClaimResponse::assigned).orElseGet(TaskClaimResponse::idle);
    }

    @PostMapping("/{workerId}/tasks/{taskId}/start")
    public AnalysisTaskRecord start(@PathVariable("workerId") String workerId,
                                    @PathVariable("taskId") String taskId)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        return taskService.markRunning(taskId, workerId);
    }

    @PostMapping(path = "/{workerId}/tasks/{taskId}/result", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnalysisTaskResultResponse result(@PathVariable("workerId") String workerId,
                                             @PathVariable("taskId") String taskId,
                                             @RequestBody TaskResultRequest request) throws SQLException {
        AnalysisTaskResult result = taskService.collectResult(taskId, workerId, request);
        try {
            return AnalysisTaskResultResponse.from(result, objectMapper.readTree(result.resultJson()));
        } catch (java.io.IOException exception) {
            throw new SQLException("Stored result JSON is invalid", exception);
        }
    }

    @PostMapping(path = "/{workerId}/tasks/{taskId}/failure", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnalysisTaskRecord fail(@PathVariable("workerId") String workerId,
                                   @PathVariable("taskId") String taskId,
                                   @RequestBody(required = false) TaskFailureRequest request)
            throws SQLException, TaskNotFoundException, TaskConflictException {
        return taskService.fail(taskId, workerId, request);
    }
}
