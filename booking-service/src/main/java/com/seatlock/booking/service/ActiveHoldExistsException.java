package com.seatlock.booking.service;

import java.util.UUID;

/**
 * 409: the user already has an unexpired hold for this show (one active hold per user per show). Its id is returned
 * so the UI can resume it.
 */
public class ActiveHoldExistsException extends BookingException {

    private final UUID holdId;

    public ActiveHoldExistsException(UUID holdId) {
        super("You already hold seats for this show (hold " + holdId + "). Release it or check out first.");
        this.holdId = holdId;
    }

    public UUID holdId() {
        return holdId;
    }
}
