package com.seatlock.booking.service;

import java.util.UUID;

/** 409: the hold became a booking at checkout, so it cannot be released any more (cancel the booking instead). */
public class HoldConvertedException extends BookingException {

    public HoldConvertedException(UUID holdId) {
        super("Hold " + holdId + " has already been checked out");
    }
}
