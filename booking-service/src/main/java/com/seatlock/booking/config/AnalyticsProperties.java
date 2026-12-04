package com.seatlock.booking.config;

import jakarta.validation.constraints.NotNull;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.analytics.*}.
 *
 * @param zone the time zone whose calendar days "bookings per day" counts in (where the business is: a booking at
 *             00:30 in Bengaluru belongs to that day, not to the previous UTC day)
 */
@Validated
@ConfigurationProperties("seatlock.analytics")
public record AnalyticsProperties(@NotNull ZoneId zone) {
}
