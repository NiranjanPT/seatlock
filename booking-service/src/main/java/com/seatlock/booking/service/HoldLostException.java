package com.seatlock.booking.service;

import java.util.UUID;

/**
 * Internal saga signal, never an HTTP response by itself: payment went through, but the hold is no longer ACTIVE or
 * no longer owns all its seats (the sweeper or the user got there first). The confirm transaction rolls back and the
 * saga compensates with a refund.
 */
class HoldLostException extends RuntimeException {

    HoldLostException(UUID holdId, String why) {
        super("Hold " + holdId + " lost before confirmation: " + why);
    }
}
