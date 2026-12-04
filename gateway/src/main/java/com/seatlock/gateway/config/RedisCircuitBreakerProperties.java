package com.seatlock.gateway.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.redis.circuit-breaker.*}: when to stop calling Redis and for how long (see
 * {@link RedisCircuitBreakerConfig}).
 *
 * @param slidingWindowSize           how many recent calls the failure rate is computed over
 * @param minimumNumberOfCalls        no decision before this many calls (one failure out of one is not an outage)
 * @param failureRateThreshold        % of failed calls (Redis errors, timeouts) in the window that opens the breaker
 * @param slowCallDurationThreshold   a call slower than this counts as slow, even if it succeeds
 * @param slowCallRateThreshold       % of slow calls in the window that opens the breaker (Redis alive but sick)
 * @param waitInOpenState             how long calls skip Redis before trial calls are let through
 * @param permittedCallsInHalfOpenState how many trial calls decide between closing and opening again
 */
@Validated
@ConfigurationProperties("seatlock.redis.circuit-breaker")
public record RedisCircuitBreakerProperties(
        @Min(1) int slidingWindowSize,
        @Min(1) int minimumNumberOfCalls,
        @DecimalMin("1") @DecimalMax("100") float failureRateThreshold,
        @NotNull Duration slowCallDurationThreshold,
        @DecimalMin("1") @DecimalMax("100") float slowCallRateThreshold,
        @NotNull Duration waitInOpenState,
        @Min(1) int permittedCallsInHalfOpenState) {
}
