package com.seatlock.booking.service;

import java.util.UUID;

/** 403: the hold exists but belongs to another user. */
public class NotHoldOwnerException extends BookingException {

    public NotHoldOwnerException(UUID holdId) {
        super("Hold " + holdId + " belongs to another user");
    }
}
