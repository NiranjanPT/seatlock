package com.seatlock.booking.api.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Confirmed bookings of one calendar day (in the analytics zone): how many, how many seats, revenue in INR. */
public record DailyRevenue(LocalDate date, long bookings, long seats, BigDecimal revenue) {
}
