package com.seatlock.booking.domain;

/**
 * A seat's state for one show: {@code AVAILABLE → HELD → BOOKED}, or {@code HELD → AVAILABLE} when the hold is
 * released, expires or its payment fails (CLAUDE.md domain rules).
 */
public enum SeatStatus {
    AVAILABLE,
    HELD,
    BOOKED
}
