package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Everything the seat-selection page needs: movie, venue, seat map and prices. Seat availability (free, held, booked)
 * comes from booking-service.
 */
public record ShowDetailsResponse(
        UUID id,
        Instant startTime,
        Instant endTime,
        MovieSummaryResponse movie,
        TheatreResponse theatre,
        ScreenResponse screen,
        SeatLayoutResponse layout,
        Map<SeatCategory, BigDecimal> prices) {
}
