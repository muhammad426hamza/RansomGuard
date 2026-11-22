package com.ransomguard.database;

import com.ransomguard.analysis.AnalysisTaskService;
import com.ransomguard.event.EndpointMessage;
import com.ransomguard.event.EventHandler;

import java.sql.SQLException;

/** Bridges validated messages to the transactional SQLite repository. */
public final class PersistentEventHandler implements EventHandler {
    private final EventRepository eventRepository;
    private final AnalysisTaskService analysisTaskService;

    public PersistentEventHandler(EventRepository eventRepository) {
        this(eventRepository, null);
    }

    public PersistentEventHandler(EventRepository eventRepository, AnalysisTaskService analysisTaskService) {
        this.eventRepository = eventRepository;
        this.analysisTaskService = analysisTaskService;
    }

    @Override
    public int handle(EndpointMessage message) throws SQLException {
        if (analysisTaskService == null) {
            eventRepository.persist(message);
        } else {
            eventRepository.persist(message, analysisTaskService::persistForBatch);
        }
        return message.events().size();
    }
}
