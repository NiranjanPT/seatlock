package com.seatlock.booking.payment;

import java.util.UUID;

/**
 * The payment provider, as the checkout saga sees it. Only a mock exists ({@link MockPaymentGateway}); a real provider
 * (Stripe, Razorpay) would be another implementation of this interface, and nothing else would change.
 *
 * <p>Both operations are <b>idempotent per booking</b>: the booking id is the provider-side idempotency key, so a
 * retried charge never charges twice and a retried refund never refunds twice. That is what makes the saga's steps
 * safe to repeat after a crash or a timeout.
 *
 * <p>Never called inside a database transaction: a slow provider must not hold a DB connection and row locks.
 */
public interface PaymentGateway {

    /**
     * Charges the booking's amount.
     *
     * @return approved (with the provider's reference) or declined
     * @throws PaymentException the provider could not be reached or did not answer: the outcome is unknown
     */
    PaymentResult charge(PaymentRequest request);

    /**
     * Refunds whatever was charged for the booking. A no-op if nothing was charged (e.g. after a declined or failed
     * charge), so it is safe to call whenever the outcome of a charge is uncertain.
     *
     * @throws PaymentException the provider could not be reached: retry later
     */
    void refund(UUID bookingId);
}
