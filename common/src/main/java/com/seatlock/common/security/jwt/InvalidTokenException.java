package com.seatlock.common.security.jwt;

/**
 * Thrown when an access token cannot be trusted: malformed, bad signature, wrong algorithm or issuer, expired, or
 * missing a required claim. Unchecked, so callers (servlet filter, reactive gateway filter) decide how to answer
 * (normally HTTP 401) without try/catch noise. The message is for logs, never for the client.
 */
public class InvalidTokenException extends RuntimeException {

    public InvalidTokenException(String message) {
        super(message);
    }

    public InvalidTokenException(String message, Throwable cause) {
        super(message, cause);
    }
}
