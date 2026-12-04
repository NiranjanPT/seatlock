package com.seatlock.booking.service;

import java.util.UUID;

/** 403: the booking belongs to another user (and the caller is not an ADMIN, where that is allowed). */
public class NotBookingOwnerException extends BookingException {

    public NotBookingOwnerException(UUID bookingId) {
        super("Booking " + bookingId + " belongs to another user");
    }
}
