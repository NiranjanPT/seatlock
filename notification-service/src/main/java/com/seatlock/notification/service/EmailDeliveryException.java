package com.seatlock.notification.service;

import java.util.UUID;

/**
 * Sending an email failed (retried, then dead-lettered). Deliberately carries only the booking id and the failure's
 * class name, not the original exception: SMTP error messages can contain the recipient's address, and this exception
 * ends up in logs and in the dead-letter record's headers.
 */
public class EmailDeliveryException extends RuntimeException {

    public EmailDeliveryException(UUID bookingId, Throwable cause) {
        super("Email for booking " + bookingId + " could not be sent (" + cause.getClass().getSimpleName() + ")");
    }
}
