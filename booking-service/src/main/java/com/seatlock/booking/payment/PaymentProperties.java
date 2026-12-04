package com.seatlock.booking.payment;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.payment.*}: the mock payment provider.
 *
 * @param simulationEnabled honour the {@code simulate} field of a checkout request (SUCCESS/FAILURE). On for local
 *                          development and the demo; when off, every charge is approved and the field is ignored, so
 *                          a client can never choose its own payment outcome.
 * @param mockLatency       how long a mock charge takes, to make the "payment happens outside the transaction"
 *                          design visible (and to give races a window locally)
 */
@Validated
@ConfigurationProperties("seatlock.payment")
public record PaymentProperties(boolean simulationEnabled, @NotNull Duration mockLatency) {
}
