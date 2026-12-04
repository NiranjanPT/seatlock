package com.seatlock.common.catalog;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What booking-service needs to know about a show: its seats and the price of each seat category. Served by
 * catalog-service's internal endpoint {@code GET /internal/v1/shows/{showId}} (CLAUDE.md decision 4) and shared here
 * so both services compile against the same contract.
 *
 * @param prices price per category in INR; every category used by {@code seats} has a price
 */
public record ShowSeatingInfo(
        UUID showId,
        UUID movieId,
        UUID theatreId,
        UUID screenId,
        Instant startTime,
        Instant endTime,
        List<SeatInfo> seats,
        Map<SeatCategory, BigDecimal> prices) {
}
