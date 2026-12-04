package com.seatlock.booking.api.dto;

import com.seatlock.booking.payment.PaymentSimulation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * Body of {@code POST /api/v1/bookings}.
 *
 * @param simulate demo/testing only: ask the mock payment provider to approve (default) or decline. Ignored unless
 *                 {@code seatlock.payment.simulation-enabled=true}.
 */
public record CheckoutRequest(
        @NotNull UUID holdId,
        @Schema(defaultValue = "SUCCESS") PaymentSimulation simulate) {

    public PaymentSimulation simulateOrDefault() {
        return simulate == null ? PaymentSimulation.SUCCESS : simulate;
    }
}
