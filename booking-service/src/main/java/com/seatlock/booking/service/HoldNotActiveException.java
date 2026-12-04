package com.seatlock.booking.service;

import com.seatlock.booking.domain.HoldStatus;
import java.util.UUID;

/** 409: checkout needs an ACTIVE hold, but this one was released or has expired. Hold the seats again. */
public class HoldNotActiveException extends BookingException {

    public HoldNotActiveException(UUID holdId, HoldStatus status) {
        super("Hold " + holdId + " is " + status + ", hold the seats again");
    }
}
