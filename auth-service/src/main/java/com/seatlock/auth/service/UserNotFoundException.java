package com.seatlock.auth.service;

import java.util.UUID;

/** No user with this id, e.g. a valid token for an account that has since been deleted (HTTP 404). */
public class UserNotFoundException extends RuntimeException {

    public UserNotFoundException(UUID id) {
        super("User " + id + " not found");
    }
}
