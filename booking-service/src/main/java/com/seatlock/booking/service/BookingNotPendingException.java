package com.seatlock.booking.service;

import java.util.UUID;

/**
 * Internal saga signal: the booking is no longer PENDING_PAYMENT when this step wanted to change it, i.e. another
 * actor (the recovery job on another replica) already finished it. The step backs off; the winner's outcome stands.
 */
class BookingNotPendingException extends RuntimeException {

    BookingNotPendingException(UUID bookingId) {
        super("Booking " + bookingId + " is no longer pending payment");
    }
}
