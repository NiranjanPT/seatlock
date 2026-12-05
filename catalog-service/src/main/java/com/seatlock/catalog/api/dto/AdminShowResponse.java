package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One row of the admin show list: the show plus the names an admin needs to recognise it, so the table needs no
 * further requests. Unlike the public showtimes, past shows are included.
 */
public record AdminShowResponse(
        UUID id,
        UUID movieId,
        String movieTitle,
        UUID theatreId,
        String theatreName,
        String city,
        UUID screenId,
        String screenName,
        Instant startTime,
        Instant endTime,
        Map<SeatCategory, BigDecimal> prices) {
}
