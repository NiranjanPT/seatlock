package com.seatlock.booking.service;

import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.RefundStatus;
import com.seatlock.booking.repository.BookingRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Booking metrics, scraped from {@code /actuator/prometheus}:
 * <ul>
 *   <li>{@code seatlock_bookings_total{status}}: bookings that reached confirmed / failed / cancelled (CLAUDE.md).
 *       Counted after the commit, by the instance that made the change.</li>
 *   <li>{@code seatlock_refunds_pending}: refunds owed but not yet confirmed by the payment provider, from the
 *       database at scrape time (global; use {@code max()} across replicas). Should hover near 0; a rising value
 *       means the provider is failing.</li>
 *   <li>{@code seatlock_refund_failures_total}: refund calls that failed (they are retried).</li>
 *   <li>{@code seatlock_checkout_duration_seconds{outcome}}: end-to-end checkout time (confirmed, failed, rejected,
 *       replayed).</li>
 * </ul>
 */
@Component
public class BookingMetrics {

    /** How a checkout request ended. */
    public enum CheckoutOutcome {
        CONFIRMED, FAILED, REJECTED, REPLAYED;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static final List<BookingStatus> COUNTED =
            List.of(BookingStatus.CONFIRMED, BookingStatus.FAILED, BookingStatus.CANCELLED);

    private final MeterRegistry registry;

    public BookingMetrics(MeterRegistry registry, BookingRepository bookings) {
        this.registry = registry;
        Gauge.builder("seatlock.refunds.pending", () -> bookings.countByRefundStatus(RefundStatus.PENDING))
                .description("Refunds owed but not yet confirmed by the payment provider (all replicas)")
                .register(registry);
        COUNTED.forEach(this::bookings);
        refundFailures();
        for (CheckoutOutcome outcome : CheckoutOutcome.values()) {
            checkoutTimer(outcome);
        }
    }

    /** A booking reached {@code status}. */
    public void booking(BookingStatus status) {
        bookings(status).increment();
    }

    public void refundFailed() {
        refundFailures().increment();
    }

    public Timer checkoutTimer(CheckoutOutcome outcome) {
        return Timer.builder("seatlock.checkout.duration")
                .description("Checkout requests, end to end")
                .tag("outcome", outcome.tag())
                .register(registry);
    }

    private Counter bookings(BookingStatus status) {
        return Counter.builder("seatlock.bookings")
                .description("Bookings by final status")
                .tag("status", status.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter refundFailures() {
        return Counter.builder("seatlock.refund.failures")
                .description("Refund calls to the payment provider that failed (retried later)")
                .register(registry);
    }
}
