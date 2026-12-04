package com.seatlock.notification.service;

import java.util.UUID;

/**
 * Another consumer has claimed this event and not finished it: a duplicate delivery during a rebalance, or a consumer
 * that crashed mid-send (its claim expires after {@code seatlock.notification.dedup.processing-ttl}). Retried with its
 * own, longer backoff, so a crashed claim expires and the email is still sent.
 */
public class EventInProgressException extends RuntimeException {

    public EventInProgressException(UUID eventId) {
        super("Event " + eventId + " is being handled by another consumer");
    }
}
