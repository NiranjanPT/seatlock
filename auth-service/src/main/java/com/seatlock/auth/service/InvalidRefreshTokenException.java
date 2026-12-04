package com.seatlock.auth.service;

/**
 * The presented refresh token is unknown, expired, revoked or was just used by a concurrent request. Answered with
 * HTTP 401 and one generic message: the client only needs to know "log in again", and telling an attacker which
 * case happened would help them.
 */
public class InvalidRefreshTokenException extends RuntimeException {

    public InvalidRefreshTokenException(String reason) {
        super(reason);
    }
}
