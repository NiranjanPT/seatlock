package com.seatlock.booking.service;

import java.util.UUID;

/** 409: the hold's time is up (the sweeper has not marked it yet). Hold the seats again. */
public class HoldExpiredException extends BookingException {

    public HoldExpiredException(UUID holdId) {
        super("Hold " + holdId + " has expired, hold the seats again");
    }
}
