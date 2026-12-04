package com.seatlock.booking.service;

import com.seatlock.booking.domain.BookingStatus;
import java.util.UUID;

/** 409: only a CONFIRMED booking can be cancelled (a failed checkout has nothing to cancel). */
public class BookingNotCancellableException extends BookingException {

    public BookingNotCancellableException(UUID bookingId, BookingStatus status) {
        super("Booking " + bookingId + " is " + status + " and cannot be cancelled");
    }
}
