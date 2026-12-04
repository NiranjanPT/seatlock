package com.seatlock.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.booking.service.RedisGuard;
import com.seatlock.booking.service.RedisUnavailableException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;

/** The breaker as configured in {@link RedisCircuitBreakerConfig}, driven through {@link RedisGuard}. */
class RedisCircuitBreakerConfigTest {

    private final RedisCircuitBreakerConfig config = new RedisCircuitBreakerConfig();
    private final CircuitBreaker breaker = config.redisCircuitBreaker(
            config.circuitBreakerRegistry(new SimpleMeterRegistry()),
            new RedisCircuitBreakerProperties(4, 2, 50, Duration.ofSeconds(1), 50, Duration.ofSeconds(30), 1));
    private final RedisGuard guard = new RedisGuard(breaker);

    @Test
    void redisFailuresOpenItAndThenRedisIsNotCalledAtAll() {
        AtomicInteger calls = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                calls.incrementAndGet();
                throw new QueryTimeoutException("Redis command timed out");
            })).isInstanceOf(QueryTimeoutException.class);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        assertThatThrownBy(() -> guard.call(() -> calls.incrementAndGet()))
                // Callers' existing "Redis is down" handling catches DataAccessException: nothing new to handle
                .isInstanceOf(RedisUnavailableException.class)
                .isInstanceOf(DataAccessException.class);
        assertThat(calls).as("the third call never reached Redis").hasValue(2);
    }

    @Test
    void otherExceptionsAreNotRedisFailures() {
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.run(() -> {
                throw new IllegalStateException("a bug, not an outage");
            })).isInstanceOf(IllegalStateException.class);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void successfulCallsKeepItClosedAndReturnTheResult() {
        assertThat(guard.call(() -> "OK")).isEqualTo("OK");
        assertThat(guard.call(() -> "OK")).isEqualTo("OK");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void theRegistryPublishesTheStateMetric() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        CircuitBreakerRegistry registry = config.circuitBreakerRegistry(meters);
        config.redisCircuitBreaker(registry,
                new RedisCircuitBreakerProperties(4, 2, 50, Duration.ofSeconds(1), 50, Duration.ofSeconds(30), 1));

        assertThat(meters.get("resilience4j.circuitbreaker.state").tag("name", "redis").tag("state", "closed")
                .gauge().value()).isEqualTo(1.0);
    }
}
