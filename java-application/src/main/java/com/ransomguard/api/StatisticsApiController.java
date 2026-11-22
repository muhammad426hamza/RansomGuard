package com.ransomguard.api;

import com.ransomguard.analysis.SystemStatistics;
import com.ransomguard.analysis.SystemStatisticsRepository;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.SQLException;

@RestController
@RequestMapping(path = "/api/v1/statistics", produces = MediaType.APPLICATION_JSON_VALUE)
public final class StatisticsApiController {
    private final SystemStatisticsRepository statisticsRepository;

    public StatisticsApiController(SystemStatisticsRepository statisticsRepository) {
        this.statisticsRepository = statisticsRepository;
    }

    @GetMapping
    public SystemStatistics get() throws SQLException {
        return statisticsRepository.read();
    }
}
