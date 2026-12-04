package com.seatlock.booking.service;

/**
 * 409: a checkout for this hold (or with this {@code Idempotency-Key}) is still running. The client should wait and
 * retry with the same key, which then returns the finished result.
 */
public class CheckoutInProgressException extends BookingException {

    public CheckoutInProgressException() {
        super("A checkout for this hold is already in progress; retry with the same Idempotency-Key");
    }
}
