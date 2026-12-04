package com.seatlock.booking.api.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * How full a show is right now.
 *
 * @param movieTitle        from the show's bookings; null if nobody has booked it yet
 * @param showStartTime     likewise
 * @param occupancyPercent  booked seats / all seats × 100, one decimal
 */
public record ShowOccupancy(UUID showId, String movieTitle, Instant showStartTime, long totalSeats, long bookedSeats,
        long heldSeats, BigDecimal occupancyPercent) {
}
