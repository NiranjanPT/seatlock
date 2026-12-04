package com.seatlock.auth.service;

/** Wrong email or password. One exception for both cases, so the API never reveals which emails are registered. */
public class InvalidCredentialsException extends RuntimeException {

    public InvalidCredentialsException() {
        super("Invalid email or password");
    }
}
