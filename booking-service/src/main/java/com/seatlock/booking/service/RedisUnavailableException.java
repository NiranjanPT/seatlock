package com.seatlock.booking.service;

import org.springframework.dao.DataAccessResourceFailureException;

/**
 * Redis was not called because its circuit breaker is open ({@link RedisGuard}). A {@code DataAccessException}, like
 * the timeout it replaces, so every caller's existing "Redis is down" handling (the database-only hold, quiet lock
 * release, skipped live update) applies unchanged.
 */
public class RedisUnavailableException extends DataAccessResourceFailureException {

    public RedisUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
