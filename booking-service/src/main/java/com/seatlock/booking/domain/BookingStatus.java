package com.seatlock.booking.domain;

/**
 * Lifecycle of a {@link Booking} through the checkout saga (P5).
 *
 * <pre>
 *   PENDING_PAYMENT ──payment approved, seats booked──► CONFIRMED ──user cancels──► CANCELLED
 *          └──declined / payment error / hold lost / abandoned──► FAILED
 * </pre>
 * CONFIRMED is the only non-final state after PENDING_PAYMENT; FAILED and CANCELLED are final.
 */
public enum BookingStatus {
    /** Created by checkout, seats still HELD; waiting for the payment step. */
    PENDING_PAYMENT,
    /** Paid; seats BOOKED; ticket issued. */
    CONFIRMED,
    /** Checkout did not complete; seats released (compensation). Final. */
    FAILED,
    /** Cancelled by the user before the cutoff; seats AVAILABLE again, refund owed. Final. */
    CANCELLED
}
