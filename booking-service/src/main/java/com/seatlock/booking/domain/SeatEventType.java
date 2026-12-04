package com.seatlock.booking.domain;

/**
 * What happened to a group of seats, as broadcast to live clients. The seat status that follows from it:
 * <ul>
 *   <li>{@code HELD} → seats are HELD (until {@code heldUntil})</li>
 *   <li>{@code RELEASED} (the user let go) and {@code EXPIRED} (time ran out) → seats are AVAILABLE again</li>
 *   <li>{@code BOOKED} → seats are BOOKED for good (checkout, P5)</li>
 * </ul>
 */
public enum SeatEventType {
    HELD, RELEASED, EXPIRED, BOOKED
}
