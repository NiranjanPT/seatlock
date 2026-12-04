package com.seatlock.booking.service;

import java.util.UUID;

/**
 * How a checkout request is answered: the HTTP status and JSON body stored with its {@code Idempotency-Key}, so the
 * first answer and every replay are identical.
 *
 * @param replayed true if this request did no work and returned the stored answer of an earlier one
 */
public record CheckoutResult(int status, String body, UUID bookingId, boolean replayed) {

    public boolean isProblem() {
        return status >= 400;
    }
}
