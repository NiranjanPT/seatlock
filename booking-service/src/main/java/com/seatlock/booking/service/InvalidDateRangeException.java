package com.seatlock.booking.service;

/** 400: an analytics period that ends before it starts or is longer than allowed. */
public class InvalidDateRangeException extends BookingException {

    public InvalidDateRangeException(String message) {
        super(message);
    }
}
