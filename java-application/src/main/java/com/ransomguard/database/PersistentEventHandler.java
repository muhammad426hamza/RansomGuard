package com.ransomguard.database;

import com.ransomguard.event.EndpointMessage;
import com.ransomguard.event.EventHandler;

import java.sql.SQLException;

/** Bridges validated messages to the transactional SQLite repository. */
public final class PersistentEventHandler implements EventHandler {
    private final EventRepository eventRepository;

    public PersistentEventHandler(EventRepository eventRepository) {
        this.eventRepository = eventRepository;
    }

    @Override
    public int handle(EndpointMessage message) throws SQLException {
        eventRepository.persist(message);
        return message.events().size();
    }
}
