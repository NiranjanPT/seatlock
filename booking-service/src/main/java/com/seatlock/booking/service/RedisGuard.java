package com.seatlock.booking.service;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;

/**
 * Runs booking's Redis calls through the {@code redis} circuit breaker (see {@code RedisCircuitBreakerConfig}).
 *
 * <p>While the breaker is closed, the call simply runs and its outcome is recorded. While it is open, the call is not
 * made at all and {@link RedisUnavailableException} (a {@code DataAccessException}) is thrown at once, which the
 * callers already treat as "Redis is down": no new error handling was needed anywhere.
 */
@Component
public class RedisGuard {

    private final CircuitBreaker breaker;

    public RedisGuard(CircuitBreaker redisCircuitBreaker) {
        this.breaker = redisCircuitBreaker;
    }

    /**
     * @throws org.springframework.dao.DataAccessException Redis failed, timed out, or was skipped (breaker open)
     */
    public <T> T call(Supplier<T> redisCall) {
        try {
            return breaker.executeSupplier(redisCall);
        } catch (CallNotPermittedException open) {
            throw new RedisUnavailableException("Redis skipped: its circuit breaker is open", open);
        }
    }

    /** {@link #call} for calls without a result. */
    public void run(Runnable redisCall) {
        call(() -> {
            redisCall.run();
            return null;
        });
    }

    /** The breaker's current state, e.g. for logs and tests. */
    public CircuitBreaker.State state() {
        return breaker.getState();
    }
}
