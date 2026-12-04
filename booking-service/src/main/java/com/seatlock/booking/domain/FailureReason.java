package com.seatlock.booking.domain;

/** Why a checkout ended as {@link BookingStatus#FAILED}. */
public enum FailureReason {
    /** The payment provider declined the charge. Nothing was taken, so no refund is owed. */
    PAYMENT_DECLINED,
    /** The payment call failed or timed out: the outcome is unknown, so a refund is issued to be safe. */
    PAYMENT_ERROR,
    /**
     * Payment went through, but the hold ended first (the sweeper expired it, or the user released it): the seats are
     * no longer ours to book, so the payment is refunded.
     */
    HOLD_LOST,
    /** Checkout stalled in PENDING_PAYMENT (e.g. the instance crashed mid-saga); recovery gave up and refunded. */
    ABANDONED
}
