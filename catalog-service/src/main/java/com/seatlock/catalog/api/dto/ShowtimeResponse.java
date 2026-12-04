package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One show in a movie's showtimes list. */
public record ShowtimeResponse(
        UUID id,
        UUID screenId,
        String screenName,
        Instant startTime,
        Instant endTime,
        Map<SeatCategory, BigDecimal> prices) {
}
