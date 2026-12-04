package com.seatlock.booking.payment;

/**
 * The provider's answer to a charge.
 *
 * @param reference the provider's payment id when approved; null when declined
 */
public record PaymentResult(boolean approved, String reference) {

    public static PaymentResult approved(String reference) {
        return new PaymentResult(true, reference);
    }

    public static PaymentResult declined() {
        return new PaymentResult(false, null);
    }
}
