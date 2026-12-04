package com.seatlock.gateway.config;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;

/**
 * The circuit breaker named {@value #REDIS} that the rate limiter's Redis call goes through ({@code RateLimiters}).
 * Same breaker, settings keys and metrics as booking-service and catalog-service, so all three behave alike when Redis
 * is down.
 *
 * <p><b>Why:</b> the gateway uses Redis only for rate-limit token buckets, and it already fails open (a request is
 * allowed when Redis cannot answer). But a Redis that hangs (paused, network partition) made every request wait for the
 * Redis command timeout first. The breaker notices the failures and then skips Redis immediately ("open"): requests are
 * allowed without delay. After {@code wait-in-open-state} it lets a few trial calls through ("half-open"); if they
 * succeed it closes again and rate limiting is back.
 *
 * <p><b>What counts as a failure:</b> only {@link DataAccessException}. SCG's {@code RedisRateLimiter} swallows Redis
 * errors itself, so {@code RateLimiters} turns its "Redis failed" answer into a {@code DataAccessException} for the
 * breaker. Calls slower than {@code slow-call-duration-threshold} count as slow, so a Redis that answers but takes
 * hundreds of milliseconds also opens the breaker.
 *
 * <p><b>Observability:</b> {@code resilience4j_circuitbreaker_state{name="redis",state="open"}} is 1 while open, plus
 * call counters by outcome (including {@code not_permitted}). Every state change is logged at WARN.
 *
 * <p>Plain Resilience4j (core + Micrometer + Reactor) configured here in code, rather than its Spring Boot starter, which
 * only exists for Boot 3. One breaker per replica: each instance judges Redis from its own calls.
 */
@Configuration(proxyBeanMethods = false)
public class RedisCircuitBreakerConfig {

    public static final String REDIS = "redis";

    private static final Logger log = LoggerFactory.getLogger(RedisCircuitBreakerConfig.class);

    @Bean
    CircuitBreakerRegistry circuitBreakerRegistry(MeterRegistry meterRegistry) {
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.ofDefaults();
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    CircuitBreaker redisCircuitBreaker(CircuitBreakerRegistry registry, RedisCircuitBreakerProperties properties) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(properties.slidingWindowSize())
                .minimumNumberOfCalls(properties.minimumNumberOfCalls())
                .failureRateThreshold(properties.failureRateThreshold())
                .slowCallDurationThreshold(properties.slowCallDurationThreshold())
                .slowCallRateThreshold(properties.slowCallRateThreshold())
                .waitDurationInOpenState(properties.waitInOpenState())
                // Half-open without waiting for the next call to notice the wait is over
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .permittedNumberOfCallsInHalfOpenState(properties.permittedCallsInHalfOpenState())
                .recordExceptions(DataAccessException.class)
                .build();
        CircuitBreaker breaker = registry.circuitBreaker(REDIS, config);
        breaker.getEventPublisher().onStateTransition(event -> log.warn("Redis circuit breaker {} → {}",
                event.getStateTransition().getFromState(), event.getStateTransition().getToState()));
        return breaker;
    }
}
