package com.seatlock.booking.config;

/**
 * A STOMP frame from a client was refused (no or invalid token, forbidden destination, client SEND). Its message is
 * sent to the client in the STOMP ERROR frame by {@link StompErrorHandler}, so it must never contain token details.
 */
public class StompAccessDeniedException extends RuntimeException {

    public StompAccessDeniedException(String message) {
        super(message);
    }
}
