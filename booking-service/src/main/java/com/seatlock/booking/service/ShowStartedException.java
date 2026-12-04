package com.seatlock.booking.service;

import java.util.UUID;

/** 409: seats can no longer be held because the show has started. */
public class ShowStartedException extends BookingException {

    public ShowStartedException(UUID showId) {
        super("Show " + showId + " has already started");
    }
}
