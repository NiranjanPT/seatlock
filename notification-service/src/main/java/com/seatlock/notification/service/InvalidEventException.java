package com.seatlock.notification.service;

import java.util.List;

/**
 * The event cannot be handled however often it is retried (missing fields, wrong topic for its type). Not retryable:
 * it goes straight to the dead-letter topic. The message names the fields, never their values (personal data).
 */
public class InvalidEventException extends RuntimeException {

    public InvalidEventException(List<String> problems) {
        super("Invalid booking event: " + String.join(", ", problems));
    }
}
