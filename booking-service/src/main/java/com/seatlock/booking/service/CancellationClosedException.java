package com.seatlock.booking.service;

import java.time.Duration;
import java.util.UUID;

/** 409: too close to (or after) the show's start: cancellation closes {@code cancel-cutoff} before it. */
public class CancellationClosedException extends BookingException {

    public CancellationClosedException(UUID bookingId, Duration cutoff) {
        super("Booking " + bookingId + " can no longer be cancelled: cancellation closes " + cutoff.toMinutes()
                + " minutes before the show starts");
    }
}
