package com.seatlock.booking.api.dto;

import com.seatlock.booking.domain.HoldStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A seat hold.
 *
 * @param amount    total price of the seats in INR, fixed when the hold was made
 * @param expiresAt the seats are released at this moment unless checkout (P5) converts the hold first
 */
public record HoldResponse(
        UUID holdId,
        UUID showId,
        List<String> seatIds,
        BigDecimal amount,
        HoldStatus status,
        Instant expiresAt) {
}
