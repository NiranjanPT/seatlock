package com.seatlock.booking.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MockPaymentGatewayTest {

    private static PaymentRequest request(UUID bookingId, PaymentSimulation simulate) {
        return new PaymentRequest(bookingId, UUID.randomUUID(), new BigDecimal("150.00"), simulate);
    }

    @Test
    void honoursTheSimulatedOutcomeWhenSimulationIsEnabled() {
        MockPaymentGateway gateway = new MockPaymentGateway(new PaymentProperties(true, Duration.ZERO));

        assertThat(gateway.charge(request(UUID.randomUUID(), PaymentSimulation.SUCCESS)).approved()).isTrue();
        PaymentResult declined = gateway.charge(request(UUID.randomUUID(), PaymentSimulation.FAILURE));
        assertThat(declined.approved()).isFalse();
        assertThat(declined.reference()).isNull();
    }

    @Test
    void ignoresTheSimulatedOutcomeWhenSimulationIsDisabled() {
        MockPaymentGateway gateway = new MockPaymentGateway(new PaymentProperties(false, Duration.ZERO));

        assertThat(gateway.charge(request(UUID.randomUUID(), PaymentSimulation.FAILURE)).approved()).isTrue();
    }

    @Test
    void chargesAreIdempotentPerBooking() {
        MockPaymentGateway gateway = new MockPaymentGateway(new PaymentProperties(true, Duration.ZERO));
        UUID bookingId = UUID.randomUUID();

        PaymentResult first = gateway.charge(request(bookingId, PaymentSimulation.SUCCESS));
        // A retry, even one asking for a different outcome, gets the first answer
        PaymentResult retry = gateway.charge(request(bookingId, PaymentSimulation.FAILURE));

        assertThat(first.reference()).startsWith("mock_pay_");
        assertThat(retry).isEqualTo(first);
    }

    @Test
    void refundsAreIdempotentAndANoOpWithoutACharge() {
        MockPaymentGateway gateway = new MockPaymentGateway(new PaymentProperties(true, Duration.ZERO));
        UUID neverCharged = UUID.randomUUID();
        UUID charged = UUID.randomUUID();
        gateway.charge(request(charged, PaymentSimulation.SUCCESS));

        gateway.refund(neverCharged);
        gateway.refund(charged);
        gateway.refund(charged);

        assertThat(gateway.isRefunded(neverCharged)).isFalse();
        assertThat(gateway.isRefunded(charged)).isTrue();
    }

    @Test
    void aRefundBeforeTheChargeDoesNotCoverTheLaterCharge() {
        MockPaymentGateway gateway = new MockPaymentGateway(new PaymentProperties(true, Duration.ZERO));
        UUID bookingId = UUID.randomUUID();

        gateway.refund(bookingId);
        gateway.charge(request(bookingId, PaymentSimulation.SUCCESS));

        assertThat(gateway.isRefunded(bookingId)).isFalse();
        gateway.refund(bookingId);
        assertThat(gateway.isRefunded(bookingId)).isTrue();
    }
}
