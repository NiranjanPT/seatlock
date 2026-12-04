package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.booking.service.CheckoutRecovery;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * The recovery job (stale checkouts, pending refunds) racing a live saga, and refund retries.
 */
class CheckoutRecoveryIT extends AbstractIntegrationTest {

    @Autowired
    CheckoutRecovery recovery;

    @Autowired
    MeterRegistry meterRegistry;

    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID alice = UUID.randomUUID();

    private Map<String, Object> checkout(UUID holdId, int expectedStatus) {
        EntityExchangeResult<byte[]> result = postCheckout(alice, UUID.randomUUID().toString(), holdId,
                PaymentSimulation.SUCCESS).expectStatus().isEqualTo(expectedStatus).expectBody().returnResult();
        return json.readValue(result.getResponseBody(), Map.class);
    }

    /**
     * Recovery (think: another replica that believes this checkout is stuck) fails the booking while its payment is in
     * flight. One outcome only: FAILED/ABANDONED with the seats free and the approved charge refunded. Never CONFIRMED
     * with released seats, never two events.
     */
    @Test
    void recoveryAbandoningACheckoutDuringPaymentWinsAndTheChargeIsStillRefunded() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");
        AtomicBoolean abandoned = new AtomicBoolean();
        payments.beforeCharge(request -> abandoned.set(recovery.abandon(request.bookingId())));

        Map<String, Object> problem = checkout(hold.holdId(), 409);

        assertThat(abandoned).isTrue();
        assertThat(problem).containsEntry("type", "urn:seatlock:problem:checkout-abandoned")
                .containsEntry("failureReason", "ABANDONED");
        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));
        assertThat(bookingStatus(bookingId)).isEqualTo("FAILED");
        assertThat(holdStatus(hold.holdId())).isEqualTo("RELEASED");
        assertThat(seatRow(show.showId(), "A1").status()).isEqualTo("AVAILABLE");
        assertThat(seatRow(show.showId(), "A2").status()).isEqualTo("AVAILABLE");
        assertThat(outboxTopics(bookingId)).containsExactly("booking.failed");
        // Recovery's refund ran before the charge existed (a no-op); the saga thread, holding the approved charge,
        // refunded it after all
        assertThat(payments.refunded(bookingId)).isTrue();
        assertThat(refundStatus(bookingId)).isEqualTo("REFUNDED");
    }

    @Test
    void recoveryLeavesAConfirmedBookingAlone() {
        ShowSeatingInfo show = catalog.newShow();
        UUID bookingId = checkout(alice, hold(alice, show.showId(), "B1").holdId()).bookingId();

        assertThat(recovery.abandon(bookingId)).isFalse();

        assertThat(bookingStatus(bookingId)).isEqualTo("CONFIRMED");
        assertThat(seatRow(show.showId(), "B1").status()).isEqualTo("BOOKED");
        assertThat(outboxTopics(bookingId)).containsExactly("booking.confirmed");
    }

    @Test
    void theScheduledRunPicksOnlyCheckoutsOlderThanStaleAfter() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B2");
        payments.beforeCharge(request -> {
            // A fresh checkout is not touched...
            assertThat(recovery.recoverStaleCheckouts()).isZero();
            // ...but one that has been pending for 10 minutes is
            jdbc.sql("UPDATE bookings SET created_at = now() - interval '10 minutes' WHERE id = ?")
                    .param(request.bookingId()).update();
            assertThat(recovery.recoverStaleCheckouts()).isEqualTo(1);
        });

        Map<String, Object> problem = checkout(hold.holdId(), 409);

        assertThat(problem).containsEntry("failureReason", "ABANDONED");
    }

    @Test
    void aFailedRefundStaysPendingUntilTheRetryJobCompletesIt() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B3");
        payments.failCharges();
        payments.failNextRefunds(1);

        Map<String, Object> problem = checkout(hold.holdId(), 502);

        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));
        assertThat(refundStatus(bookingId)).isEqualTo("PENDING");
        assertThat(meterRegistry.get("seatlock.refunds.pending").gauge().value()).isGreaterThanOrEqualTo(1);
        assertThat(meterRegistry.get("seatlock.refund.failures").counter().count()).isGreaterThanOrEqualTo(1);

        // Not yet due for a retry (refund-retry-after = 30s)...
        recovery.retryPendingRefunds();
        assertThat(refundStatus(bookingId)).isEqualTo("PENDING");
        // ...but once it is
        jdbc.sql("UPDATE bookings SET updated_at = now() - interval '1 minute' WHERE id = ?").param(bookingId)
                .update();
        assertThat(recovery.retryPendingRefunds()).isGreaterThanOrEqualTo(1);
        assertThat(refundStatus(bookingId)).isEqualTo("REFUNDED");
        assertThat(payments.refundCalls(bookingId)).isEqualTo(2);
    }
}
