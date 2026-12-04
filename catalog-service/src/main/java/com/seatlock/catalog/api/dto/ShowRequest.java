package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatCategory;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Schedule or reschedule (PUT) a show. The end time is computed from the movie's duration.
 *
 * @param prices INR price per seat category; must cover every category in the screen's layout
 */
public record ShowRequest(
        @NotNull UUID movieId,
        @NotNull UUID screenId,
        @NotNull @Future Instant startTime,
        @NotEmpty Map<@NotNull SeatCategory,
                @NotNull @DecimalMin("0.00") @Digits(integer = 8, fraction = 2) BigDecimal> prices) {
}
