package com.seatlock.booking.service;

import com.seatlock.booking.config.CheckoutProperties;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.booking.domain.RefundStatus;
import com.seatlock.booking.repository.BookingRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/**
 * The saga's safety net for crashes:
 * <ul>
 *   <li><b>Stale checkouts:</b> a booking still PENDING_PAYMENT after {@code stale-after} means the instance running
 *       its saga died (or hung) between "begin" and "confirm/compensate". It is failed as ABANDONED with a refund owed
 *       (the payment outcome is unknown; the provider's refund is a no-op if nothing was charged), and its seats are
 *       released.</li>
 *   <li><b>Refunds:</b> refunds still PENDING after {@code refund-retry-after} are retried.</li>
 * </ul>
 * Safe on every replica at once: {@link CheckoutSteps#compensate} only changes a booking that is still pending, and
 * {@code @Version} lets one of two concurrent attempts win; refunds are idempotent.
 */
@Component
public class CheckoutRecovery {

    private static final Logger log = LoggerFactory.getLogger(CheckoutRecovery.class);

    private final BookingRepository bookings;
    private final CheckoutSteps steps;
    private final RefundService refunds;
    private final CheckoutProperties properties;
    private final Clock clock;

    public CheckoutRecovery(BookingRepository bookings, CheckoutSteps steps, RefundService refunds,
            CheckoutProperties properties, Clock clock) {
        this.bookings = bookings;
        this.steps = steps;
        this.refunds = refunds;
        this.properties = properties;
        this.clock = clock;
    }

    /** @return how many stale checkouts this run abandoned */
    public int recoverStaleCheckouts() {
        return recoverCheckoutsOlderThan(properties.staleAfter());
    }

    /** As {@link #recoverStaleCheckouts()}, with an explicit age (tests). */
    public int recoverCheckoutsOlderThan(Duration age) {
        Instant before = clock.instant().minus(age);
        List<UUID> stale = bookings.findIdsByStatusCreatedBefore(BookingStatus.PENDING_PAYMENT, before,
                Limit.of(properties.recovery().batchSize()));
        int abandoned = 0;
        for (UUID bookingId : stale) {
            try {
                if (abandon(bookingId)) {
                    abandoned++;
                }
            } catch (RuntimeException e) {
                log.warn("Could not recover stale checkout {}: {}", bookingId, e.toString());
            }
        }
        if (abandoned > 0) {
            log.info("Abandoned {} stale checkout(s)", abandoned);
        }
        return abandoned;
    }

    /**
     * Fails one pending booking as ABANDONED (refund owed) and releases its seats, then refunds.
     *
     * @return true if this call abandoned it; false if it had already finished (e.g. confirmed meanwhile)
     */
    public boolean abandon(UUID bookingId) {
        boolean abandoned = steps.compensate(bookingId, FailureReason.ABANDONED, true);
        if (abandoned) {
            refunds.refundIfOwed(bookingId);
        }
        return abandoned;
    }

    /** @return how many pending refunds were completed in this run */
    public int retryPendingRefunds() {
        Instant before = clock.instant().minus(properties.refundRetryAfter());
        List<UUID> pending = bookings.findIdsByRefundStatusUpdatedBefore(RefundStatus.PENDING, before,
                Limit.of(properties.recovery().batchSize()));
        int done = 0;
        for (UUID bookingId : pending) {
            if (refunds.refundIfOwed(bookingId)) {
                done++;
            }
        }
        return done;
    }
}
