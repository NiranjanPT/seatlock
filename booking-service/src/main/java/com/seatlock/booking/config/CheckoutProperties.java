package com.seatlock.booking.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.checkout.*}: the checkout saga's safety nets.
 *
 * @param staleAfter           a booking still in PENDING_PAYMENT after this long is assumed abandoned (the instance
 *                             running its saga died) and is failed + refunded by the recovery job. Must be well above
 *                             any real payment latency.
 * @param refundRetryAfter     a refund still PENDING this long after it was recorded is retried by the recovery job
 * @param idempotencyRetention how long {@code Idempotency-Key}s are remembered
 * @param recovery             the scheduled job doing both
 */
@Validated
@ConfigurationProperties("seatlock.checkout")
public record CheckoutProperties(
        @NotNull Duration staleAfter,
        @NotNull Duration refundRetryAfter,
        @NotNull Duration idempotencyRetention,
        @NotNull @Valid Job recovery) {

    /**
     * @param enabled   run it in this instance (safe on every replica at once)
     * @param interval  pause between two runs
     * @param batchSize most bookings handled per run
     */
    public record Job(boolean enabled, @NotNull Duration interval, @Min(1) int batchSize) {
    }
}
