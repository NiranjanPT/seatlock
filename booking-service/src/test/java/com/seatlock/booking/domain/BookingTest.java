package com.seatlock.booking.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BookingTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    private static Booking pending() {
        SeatHold hold = new SeatHold(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), List.of("A1", "A2"),
                new BigDecimal("300.00"), NOW.plusSeconds(300));
        return new Booking(hold, "a@example.com", "A", new ShowSnapshot(UUID.randomUUID(), "Orbit", "Garden City",
                "Screen 1", "Bengaluru", NOW.plusSeconds(86_400)));
    }

    @Test
    void aNewBookingCopiesTheHoldAndWaitsForPayment() {
        Booking booking = pending();

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.PENDING_PAYMENT);
        assertThat(booking.getSeatIds()).containsExactly("A1", "A2");
        assertThat(booking.getAmount()).isEqualByComparingTo("300.00");
        assertThat(booking.getRefundStatus()).isEqualTo(RefundStatus.NONE);
    }

    @Test
    void confirmThenCancelOwesARefund() {
        Booking booking = pending();
        booking.confirm("ref", "AAAA-BBBB-CCCC-DDDD", NOW);
        booking.cancel(NOW);

        assertThat(booking.getStatus()).isEqualTo(BookingStatus.CANCELLED);
        assertThat(booking.getTicketCode()).isEqualTo("AAAA-BBBB-CCCC-DDDD");
        assertThat(booking.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
        booking.markRefunded(NOW);
        assertThat(booking.getRefundStatus()).isEqualTo(RefundStatus.REFUNDED);
    }

    @Test
    void failingRecordsTheReasonAndOnlyOwesARefundWhenAsked() {
        Booking declined = pending();
        declined.fail(FailureReason.PAYMENT_DECLINED, false, NOW);
        Booking lost = pending();
        lost.fail(FailureReason.HOLD_LOST, true, NOW);

        assertThat(declined.getRefundStatus()).isEqualTo(RefundStatus.NONE);
        assertThat(lost.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
        assertThat(lost.getFailureReason()).isEqualTo(FailureReason.HOLD_LOST);
    }

    @Test
    void illegalTransitionsAreRefused() {
        Booking failed = pending();
        failed.fail(FailureReason.ABANDONED, true, NOW);

        assertThatThrownBy(() -> failed.confirm("ref", "AAAA-BBBB-CCCC-DDDD", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.fail(FailureReason.HOLD_LOST, true, NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> failed.cancel(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pending().cancel(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pending().markRefunded(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> pending().oweRefund()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRefundCanBeOwedAgainAfterBeingMarkedRefunded() {
        Booking booking = pending();
        booking.fail(FailureReason.ABANDONED, true, NOW);
        booking.markRefunded(NOW);

        booking.oweRefund();

        assertThat(booking.getRefundStatus()).isEqualTo(RefundStatus.PENDING);
        assertThat(booking.getRefundedAt()).isNull();
    }
}
