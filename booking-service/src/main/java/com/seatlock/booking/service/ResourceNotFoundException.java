package com.seatlock.booking.service;

/** A show or hold that does not exist (404). */
public class ResourceNotFoundException extends BookingException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}
