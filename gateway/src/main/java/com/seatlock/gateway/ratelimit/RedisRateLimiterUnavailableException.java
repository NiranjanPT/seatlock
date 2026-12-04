package com.seatlock.gateway.ratelimit;

import org.springframework.dao.DataAccessResourceFailureException;

/**
 * The rate limiter could not reach Redis. SCG's {@code RedisRateLimiter} reports this only as an "allowed" answer with
 * {@code X-RateLimit-Remaining: -1}; {@link RateLimiters} turns that answer into this exception so the {@code redis}
 * circuit breaker records it as a failure. A {@code DataAccessException}, like booking's {@code RedisUnavailableException},
 * because that is what the breaker records.
 */
public class RedisRateLimiterUnavailableException extends DataAccessResourceFailureException {

    public RedisRateLimiterUnavailableException(String message) {
        super(message);
    }
}
