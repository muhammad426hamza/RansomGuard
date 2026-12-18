package com.ransomguard.api;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import com.ransomguard.analysis.TaskConflictException;
import com.ransomguard.analysis.TaskNotFoundException;
import com.ransomguard.database.ActiveAnalysisTasksException;
import com.ransomguard.worker.WorkerNotFoundException;

import java.sql.SQLException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

@RestControllerAdvice
public final class ApiExceptionHandler {
    private static final Logger LOGGER = Logger.getLogger(ApiExceptionHandler.class.getName());

    @ExceptionHandler(InvalidApiRequestException.class)
    public ResponseEntity<ApiErrorResponse> invalidRequest(InvalidApiRequestException exception) {
        return ResponseEntity.badRequest()
                .body(ApiErrorResponse.of("INVALID_PARAMETER", exception.getMessage()));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiErrorResponse> invalidParameterType(MethodArgumentTypeMismatchException exception) {
        return ResponseEntity.badRequest().body(ApiErrorResponse.of("INVALID_PARAMETER",
                "Query parameter '" + exception.getName() + "' has an invalid value"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiErrorResponse> invalidArgument(IllegalArgumentException exception) {
        String message = exception.getMessage() == null ? "Request parameters are invalid" : exception.getMessage();
        return ResponseEntity.badRequest().body(ApiErrorResponse.of("INVALID_REQUEST", message));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiErrorResponse> invalidJson(HttpMessageNotReadableException exception) {
        return ResponseEntity.badRequest().body(
                ApiErrorResponse.of("INVALID_JSON", "Request body must contain valid JSON"));
    }

    @ExceptionHandler({TaskNotFoundException.class, WorkerNotFoundException.class})
    public ResponseEntity<ApiErrorResponse> resourceNotFound(RuntimeException exception) {
        String code = exception instanceof TaskNotFoundException ? "TASK_NOT_FOUND" : "WORKER_NOT_FOUND";
        String message = code.equals("TASK_NOT_FOUND") ? "The requested task was not found"
                : "The requested worker was not found";
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiErrorResponse.of(code, message));
    }

    @ExceptionHandler(TaskConflictException.class)
    public ResponseEntity<ApiErrorResponse> taskConflict(TaskConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of("TASK_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(ActiveAnalysisTasksException.class)
    public ResponseEntity<ApiErrorResponse> analysisResetBlocked(ActiveAnalysisTasksException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiErrorResponse.of("ANALYSIS_RESET_BLOCKED", exception.getMessage()));
    }

    @ExceptionHandler(SQLException.class)
    public ResponseEntity<ApiErrorResponse> databaseUnavailable(SQLException exception) {
        LOGGER.log(Level.SEVERE, "REST request could not read from SQLite", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiErrorResponse.of("DATABASE_UNAVAILABLE", "The database is temporarily unavailable"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiErrorResponse> methodNotAllowed(HttpRequestMethodNotSupportedException exception) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED);
        if (exception.getSupportedHttpMethods() != null) {
            String allow = exception.getSupportedHttpMethods().stream()
                    .map(method -> method.name())
                    .collect(Collectors.joining(", "));
            response.header(HttpHeaders.ALLOW, allow);
        }
        return response.body(ApiErrorResponse.of("METHOD_NOT_ALLOWED", "The HTTP method is not supported for this route"));
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ApiErrorResponse> notFound(Exception exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiErrorResponse.of("NOT_FOUND", "The requested API route was not found"));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiErrorResponse> unexpectedError(Exception exception) {
        LOGGER.log(Level.SEVERE, "Unexpected error while handling REST request", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiErrorResponse.of("INTERNAL_ERROR", "An unexpected server error occurred"));
    }
}
