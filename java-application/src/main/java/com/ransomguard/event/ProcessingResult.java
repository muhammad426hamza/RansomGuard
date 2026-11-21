package com.ransomguard.event;

public record ProcessingResult(EndpointMessage message, int acceptedEvents) {
}
