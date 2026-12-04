package com.seatlock.booking.payment;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * @param bookingId the provider-side idempotency key
 * @param amount    in INR
 * @param simulate  what the mock provider should answer (demo/testing only; ignored unless simulation is enabled)
 */
public record PaymentRequest(UUID bookingId, UUID userId, BigDecimal amount, PaymentSimulation simulate) {
}
