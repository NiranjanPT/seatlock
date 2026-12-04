package com.seatlock.booking.payment;

/** The payment provider failed or timed out: the outcome of the call is unknown. */
public class PaymentException extends RuntimeException {

    public PaymentException(String message) {
        super(message);
    }

    public PaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}
