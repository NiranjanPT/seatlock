package com.seatlock.booking.service;

/** 422: the {@code Idempotency-Key} was already used for a different request body (a client bug). */
public class IdempotencyKeyReusedException extends BookingException {

    public IdempotencyKeyReusedException() {
        super("This Idempotency-Key was already used for a different request");
    }
}
