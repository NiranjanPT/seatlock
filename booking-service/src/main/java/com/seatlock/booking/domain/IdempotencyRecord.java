package com.seatlock.booking.domain;

import java.util.UUID;

/**
 * One row of {@code idempotency_keys}: the first checkout request a user sent with a given {@code Idempotency-Key},
 * and, once the saga has finished, the exact response it got.
 *
 * @param requestHash    SHA-256 (hex) of the request body, to spot a key reused for a different request
 * @param responseStatus null while IN_PROGRESS
 * @param responseBody   JSON, null while IN_PROGRESS
 */
public record IdempotencyRecord(UUID userId, String idempotencyKey, String requestHash, UUID bookingId, Status status,
        Integer responseStatus, String responseBody) {

    public enum Status {
        IN_PROGRESS, COMPLETED
    }

    public boolean isCompleted() {
        return status == Status.COMPLETED;
    }
}
