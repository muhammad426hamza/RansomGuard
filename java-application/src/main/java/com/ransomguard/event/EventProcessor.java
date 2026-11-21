package com.ransomguard.event;

/** Validates a message before handing it to the persistence or analysis layer. */
public final class EventProcessor {
    private final EventValidator validator;
    private final EventHandler handler;

    public EventProcessor(EventValidator validator, EventHandler handler) {
        this.validator = validator;
        this.handler = handler;
    }

    public ProcessingResult process(String rawMessage)
            throws EventValidationException, EventProcessingException {
        EndpointMessage message = validator.validate(rawMessage);
        try {
            int acceptedEvents = handler.handle(message);
            return new ProcessingResult(message, acceptedEvents);
        } catch (Exception exception) {
            throw new EventProcessingException("Event message could not be persisted", exception);
        }
    }
}
