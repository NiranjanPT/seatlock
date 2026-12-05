package com.seatlock.catalog.config;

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
 * The circuit breaker named {@value #REDIS} that the cache's Redis calls go through
 * ({@link CircuitBreakingRedisCacheWriter}). Same breaker, settings keys and metrics as booking-service and the gateway,
 * so all three behave alike when Redis is down.
 *
 * <p><b>Why:</b> Redis is only a read cache here; PostgreSQL is the source of truth. But a Redis that hangs (paused,
 * network partition) made every cached read wait for the Redis command timeout (500 ms), and the put after it as long
 * again, before the database answered. The breaker notices the failures and then skips Redis immediately ("open"): reads go straight
 * to PostgreSQL. After {@code wait-in-open-state} it lets a few trial calls through ("half-open"); if they succeed it
 * closes again and caching resumes.
 *
 * <p><b>What counts as a failure:</b> only {@link DataAccessException}, which is how Spring Data Redis reports
 * connection failures, timeouts and command errors. Calls slower than {@code slow-call-duration-threshold} count as
 * slow, so a Redis that answers but takes 250 ms or more per call also opens the breaker.
 *
 * <p><b>Observability:</b> {@code resilience4j_circuitbreaker_state{name="redis",state="open"}} is 1 while open, plus
 * call counters by outcome (including {@code not_permitted}). Every state change is logged at WARN.
 *
 * <p>Plain Resilience4j (core + Micrometer) configured here in code, rather than its Spring Boot starter, which only
 * exists for Boot 3. One breaker per replica: each instance judges Redis from its own calls.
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
