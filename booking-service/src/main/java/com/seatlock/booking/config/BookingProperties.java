package com.seatlock.booking.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.booking.*}: the seat-hold rules.
 *
 * @param holdTtl         how long held seats stay reserved: the Redis lock TTL and {@code seat_holds.expires_at}.
 *                        Whole seconds, because the lock uses {@code SET ... EX seconds}.
 * @param maxSeatsPerHold most seats in one hold
 * @param sweeper         the job that releases expired holds
 * @param cancelCutoff    a confirmed booking can be cancelled until this long before the show starts
 */
@Validated
@ConfigurationProperties("seatlock.booking")
public record BookingProperties(
        @NotNull @DurationMin(seconds = 1) Duration holdTtl,
        @Min(1) @Max(50) int maxSeatsPerHold,
        @NotNull @Valid Sweeper sweeper,
        @NotNull Duration cancelCutoff) {

    /**
     * @param enabled   run the scheduled sweep in this instance
     * @param interval  pause between two sweeps
     * @param batchSize most holds expired per sweep
     */
    public record Sweeper(boolean enabled, @NotNull Duration interval, @Min(1) int batchSize) {
    }
}
