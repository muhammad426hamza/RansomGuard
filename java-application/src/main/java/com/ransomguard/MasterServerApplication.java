package com.ransomguard;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ransomguard.analysis.AnalysisTaskRepository;
import com.ransomguard.analysis.AnalysisTaskService;
import com.ransomguard.analysis.ResultCollector;
import com.ransomguard.analysis.SystemStatisticsRepository;
import com.ransomguard.database.AlertRepository;
import com.ransomguard.database.AnalysisSessionRepository;
import com.ransomguard.database.DatabaseManager;
import com.ransomguard.database.EndpointRepository;
import com.ransomguard.database.EventRepository;
import com.ransomguard.database.PersistentEventHandler;
import com.ransomguard.event.EventProcessor;
import com.ransomguard.event.EventValidator;
import com.ransomguard.server.TcpServer;
import com.ransomguard.server.TcpServerLifecycle;
import com.ransomguard.worker.WorkerHeartbeatMonitor;
import com.ransomguard.worker.WorkerRegistry;
import com.ransomguard.worker.WorkerRepository;
import org.springframework.boot.SpringApplication;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;

@SpringBootApplication
@EnableScheduling
public class MasterServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(MasterServerApplication.class, args);
    }

    @Bean
    DatabaseManager databaseManager(@Value("${ransomguard.db.path:data/ransomguard.db}") String path)
            throws SQLException, IOException {
        return new DatabaseManager(Path.of(path));
    }

    @Bean
    EndpointRepository endpointRepository(DatabaseManager databaseManager) {
        return new EndpointRepository(databaseManager);
    }

    @Bean
    AnalysisSessionRepository analysisSessionRepository(DatabaseManager databaseManager) {
        return new AnalysisSessionRepository(databaseManager);
    }

    @Bean
    EventRepository eventRepository(DatabaseManager databaseManager, EndpointRepository endpointRepository,
                                    AnalysisSessionRepository sessionRepository) {
        return new EventRepository(databaseManager, endpointRepository, sessionRepository);
    }

    @Bean
    AlertRepository alertRepository(DatabaseManager databaseManager, AnalysisSessionRepository sessionRepository) {
        return new AlertRepository(databaseManager, sessionRepository);
    }

    @Bean
    WorkerRepository workerRepository(DatabaseManager databaseManager, ObjectMapper objectMapper) {
        return new WorkerRepository(databaseManager, objectMapper);
    }

    @Bean
    AnalysisTaskRepository analysisTaskRepository(DatabaseManager databaseManager,
                                                  AnalysisSessionRepository sessionRepository) {
        return new AnalysisTaskRepository(databaseManager, sessionRepository);
    }

    @Bean
    SystemStatisticsRepository systemStatisticsRepository(DatabaseManager databaseManager) {
        return new SystemStatisticsRepository(databaseManager);
    }

    @Bean
    ResultCollector resultCollector(AnalysisTaskRepository taskRepository, ObjectMapper objectMapper) {
        return new ResultCollector(taskRepository, objectMapper);
    }

    @Bean
    AnalysisTaskService analysisTaskService(AnalysisTaskRepository taskRepository,
                                           ResultCollector resultCollector,
                                           ObjectMapper objectMapper,
                                           @Value("${ransomguard.tasks.max-attempts:3}") int maxAttempts) {
        return new AnalysisTaskService(taskRepository, resultCollector, objectMapper, maxAttempts);
    }

    @Bean
    WorkerRegistry workerRegistry(WorkerRepository workerRepository,
                                  AnalysisTaskRepository taskRepository,
                                  @Value("${ransomguard.workers.heartbeat-timeout:30s}") Duration heartbeatTimeout) {
        return new WorkerRegistry(workerRepository, taskRepository, heartbeatTimeout);
    }

    @Bean
    WorkerHeartbeatMonitor workerHeartbeatMonitor(WorkerRegistry workerRegistry) {
        return new WorkerHeartbeatMonitor(workerRegistry);
    }

    @Bean
    EventProcessor eventProcessor(EventRepository eventRepository, AnalysisTaskService analysisTaskService) {
        return new EventProcessor(new EventValidator(),
                new PersistentEventHandler(eventRepository, analysisTaskService));
    }

    @Bean
    TcpServer tcpServer(EventProcessor eventProcessor,
                        @Value("${ransomguard.tcp.port:5050}") int port) {
        return new TcpServer(port, eventProcessor, TcpServer.DEFAULT_WORKER_COUNT,
                TcpServer.DEFAULT_QUEUE_CAPACITY, TcpServer.DEFAULT_SOCKET_TIMEOUT_MILLIS);
    }

    @Bean
    TcpServerLifecycle tcpServerLifecycle(TcpServer tcpServer) {
        return new TcpServerLifecycle(tcpServer);
    }
}
