package com.seatlock.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.gateway.ratelimit.RedisRateLimiterUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/**
 * The breaker as configured in {@link RedisCircuitBreakerConfig}, driven through the Reactor operator as in
 * {@code RateLimiters}.
 */
class RedisCircuitBreakerConfigTest {

    private static final RedisCircuitBreakerProperties PROPERTIES =
            new RedisCircuitBreakerProperties(4, 2, 50, Duration.ofSeconds(1), 50, Duration.ofSeconds(30), 1);

    private final RedisCircuitBreakerConfig config = new RedisCircuitBreakerConfig();
    private final CircuitBreaker breaker = config.redisCircuitBreaker(
            config.circuitBreakerRegistry(new SimpleMeterRegistry()), PROPERTIES);

    private final AtomicInteger redisCalls = new AtomicInteger();

    /** A stand-in for the rate limiter's Redis call; counts subscriptions, i.e. calls that really reached "Redis". */
    private <T> Mono<T> redisCall(Mono<T> outcome) {
        return Mono.defer(() -> {
            redisCalls.incrementAndGet();
            return outcome;
        }).transformDeferred(CircuitBreakerOperator.of(breaker));
    }

    @Test
    void redisFailuresOpenItAndThenRedisIsNotCalledAtAll() {
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> redisCall(Mono.error(new RedisRateLimiterUnavailableException("down"))).block())
                    .isInstanceOf(RedisRateLimiterUnavailableException.class);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        assertThatThrownBy(() -> redisCall(Mono.just("allowed")).block())
                .isInstanceOf(CallNotPermittedException.class);
        assertThat(redisCalls).as("the third call never reached Redis").hasValue(2);
    }

    @Test
    void otherExceptionsAreNotRedisFailures() {
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> redisCall(Mono.error(new IllegalStateException("a bug, not an outage"))).block())
                    .isInstanceOf(IllegalStateException.class);
        }
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void successfulCallsKeepItClosedAndReturnTheResult() {
        assertThat(redisCall(Mono.just("allowed")).block()).isEqualTo("allowed");
        assertThat(redisCall(Mono.just("allowed")).block()).isEqualTo("allowed");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void theRegistryPublishesTheStateMetric() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        CircuitBreakerRegistry registry = config.circuitBreakerRegistry(meters);
        config.redisCircuitBreaker(registry, PROPERTIES);

        assertThat(meters.get("resilience4j.circuitbreaker.state").tag("name", "redis").tag("state", "closed")
                .gauge().value()).isEqualTo(1.0);
    }
}
