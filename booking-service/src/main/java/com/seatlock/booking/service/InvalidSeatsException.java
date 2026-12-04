package com.seatlock.booking.service;

/**
 * 400: the requested seat list breaks a rule the request DTO cannot check by itself (duplicates, too many seats,
 * seats that are not in the show's layout).
 */
public class InvalidSeatsException extends BookingException {

    public InvalidSeatsException(String message) {
        super(message);
    }
}
