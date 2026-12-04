package com.seatlock.booking.domain;

/** Lifecycle of a {@link SeatHold}. Only {@code ACTIVE} holds own seats; the other three are final. */
public enum HoldStatus {
    /** Seats are reserved for the user until {@code expiresAt}. */
    ACTIVE,
    /** The user let the seats go (or checkout failed and compensated, P5). */
    RELEASED,
    /** Time ran out; the sweeper (or a newer hold by the same user) freed the seats. */
    EXPIRED,
    /** Checkout succeeded: the seats now belong to a booking (P5). */
    CONVERTED
}
