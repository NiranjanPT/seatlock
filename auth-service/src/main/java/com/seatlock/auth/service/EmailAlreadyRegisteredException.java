package com.seatlock.auth.service;

/** Registration with an email that already has an account (HTTP 409). */
public class EmailAlreadyRegisteredException extends RuntimeException {

    public EmailAlreadyRegisteredException(String email) {
        super("An account with email " + email + " already exists");
    }
}
