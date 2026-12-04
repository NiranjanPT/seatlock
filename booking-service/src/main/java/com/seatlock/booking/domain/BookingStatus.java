package com.seatlock.booking.domain;

/** Lifecycle of a {@link Booking} through the checkout saga (P5). */
public enum BookingStatus {
    PENDING,
    CONFIRMED,
    FAILED,
    CANCELLED
}
