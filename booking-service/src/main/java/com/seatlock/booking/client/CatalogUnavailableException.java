package com.seatlock.booking.client;

/** catalog-service could not be reached, timed out or failed (503: try again later). */
public class CatalogUnavailableException extends RuntimeException {

    public CatalogUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
