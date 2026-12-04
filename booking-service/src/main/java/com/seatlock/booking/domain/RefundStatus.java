package com.seatlock.booking.domain;

/**
 * Whether money has to go back to the user. Set to {@link #PENDING} in the same transaction as the state change that
 * owes the refund (cancel, a failed checkout after a charge), so the obligation is recorded atomically; the refund
 * itself is a call to the payment provider after the commit, retried by a scheduled job until it is
 * {@link #REFUNDED}.
 */
public enum RefundStatus {
    NONE,
    PENDING,
    REFUNDED
}
