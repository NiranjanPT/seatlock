package com.seatlock.booking.api.dto;

import java.math.BigDecimal;
import java.util.UUID;

/** Confirmed bookings of one movie in the period. */
public record MovieRevenue(UUID movieId, String movieTitle, long bookings, long seats, BigDecimal revenue) {
}
