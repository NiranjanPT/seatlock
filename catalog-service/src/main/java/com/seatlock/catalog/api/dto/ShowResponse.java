package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A show as returned to the admin after scheduling it. */
public record ShowResponse(
        UUID id,
        UUID movieId,
        UUID screenId,
        Instant startTime,
        Instant endTime,
        Map<SeatCategory, BigDecimal> prices) {
}
