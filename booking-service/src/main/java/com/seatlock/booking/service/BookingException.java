package com.seatlock.booking.service;

/**
 * Base class of the errors a client can cause and fix (4xx): a missing show, taken seats, someone else's hold. Anything
 * else is a server-side failure.
 */
public abstract class BookingException extends RuntimeException {

    protected BookingException(String message) {
        super(message);
    }
}
