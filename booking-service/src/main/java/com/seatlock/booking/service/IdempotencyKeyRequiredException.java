package com.seatlock.booking.service;

/** 400: checkout needs an {@code Idempotency-Key} header (1–100 printable ASCII characters, e.g. a UUID). */
public class IdempotencyKeyRequiredException extends BookingException {

    public IdempotencyKeyRequiredException(String message) {
        super(message);
    }
}
