package com.seatlock.booking.service;

import java.util.List;

/**
 * 409: some requested seats are held or booked by someone else. The response lists them, so the UI can deselect
 * exactly those.
 */
public class SeatsUnavailableException extends BookingException {

    private final List<String> seatIds;

    public SeatsUnavailableException(List<String> seatIds) {
        super("Seats not available: " + String.join(", ", seatIds));
        this.seatIds = List.copyOf(seatIds);
    }

    public List<String> seatIds() {
        return seatIds;
    }
}
