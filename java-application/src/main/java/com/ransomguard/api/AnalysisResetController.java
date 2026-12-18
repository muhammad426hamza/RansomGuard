package com.ransomguard.api;

import com.ransomguard.database.AnalysisSessionRepository;
import com.ransomguard.database.AnalysisSessionTransition;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

/** Starts a new dashboard analysis window without deleting previous evidence. */
@RestController
@RequestMapping(path = "/api/v1/analysis", produces = MediaType.APPLICATION_JSON_VALUE)
public final class AnalysisResetController {
    private final AnalysisSessionRepository sessionRepository;

    public AnalysisResetController(AnalysisSessionRepository sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    @PostMapping(path = "/reset")
    public AnalysisResetResponse reset() throws SQLException {
        AnalysisSessionTransition transition = sessionRepository.reset();
        return new AnalysisResetResponse("RESET", transition.previousSession().sessionId(),
                transition.activeSession().sessionId(), transition.activeSession().startedAtUtc(), true);
    }
}
