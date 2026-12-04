package com.seatlock.booking.service;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.RefundStatus;
import com.seatlock.booking.payment.PaymentGateway;
import com.seatlock.booking.repository.BookingRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Pays back refunds that a committed state change recorded as owed ({@code refund_status = PENDING}).
 *
 * <p>Why in two parts: the obligation is written in the same transaction as the cancel/failure, so it can never be
 * lost; the call to the payment provider happens afterwards, outside any transaction (it is slow and remote). If that
 * call fails, the booking simply stays PENDING and {@link CheckoutRecovery} retries it. The provider's refund is
 * idempotent per booking, so a retry after "refunded, but we crashed before recording it" is harmless.
 */
@Component
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private final BookingRepository bookings;
    private final PaymentGateway payment;
    private final TransactionTemplate transaction;
    private final BookingMetrics metrics;
    private final Clock clock;

    public RefundService(BookingRepository bookings, PaymentGateway payment, TransactionTemplate transaction,
            BookingMetrics metrics, Clock clock) {
        this.bookings = bookings;
        this.payment = payment;
        this.transaction = transaction;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Refunds the booking if a refund is owed and records it as REFUNDED.
     *
     * @return true if no refund is owed (any more); false if the provider failed and the refund stays PENDING
     */
    public boolean refundIfOwed(UUID bookingId) {
        Booking booking = bookings.findById(bookingId).orElse(null);
        if (booking == null || booking.getRefundStatus() != RefundStatus.PENDING) {
            return true;
        }
        try {
            payment.refund(bookingId);
        } catch (RuntimeException e) {
            metrics.refundFailed();
            log.warn("Refund for booking {} failed, will retry: {}", bookingId, e.toString());
            return false;
        }
        markRefunded(bookingId);
        return true;
    }

    /**
     * For the saga thread that got an <b>approved</b> charge but could not confirm the booking (the hold was lost, or
     * recovery finished the booking first): whatever the booking says, that charge must be refunded. Recovery may have
     * run its refund before this charge existed, which the provider treated as a no-op, and marked the booking
     * REFUNDED; so the obligation is recorded again (PENDING, same {@code @Version} rules) and then paid back. The
     * provider's refund is idempotent, so a second refund of the same booking is harmless.
     */
    public void refundApprovedCharge(UUID bookingId) {
        for (int attempt = 1; ; attempt++) {
            try {
                transaction.executeWithoutResult(status -> {
                    Booking booking = bookings.findById(bookingId).orElseThrow();
                    if (booking.getRefundStatus() != RefundStatus.PENDING) {
                        booking.oweRefund();
                        bookings.saveAndFlush(booking);
                    }
                });
                break;
            } catch (OptimisticLockingFailureException e) {
                if (attempt == 3) {
                    throw e;
                }
            }
        }
        refundIfOwed(bookingId);
    }

    /** Through the entity, so {@code @Version} applies; a conflict (a concurrent change) is retried once. */
    private void markRefunded(UUID bookingId) {
        for (int attempt = 1; ; attempt++) {
            try {
                transaction.executeWithoutResult(status -> {
                    Booking booking = bookings.findById(bookingId).orElseThrow();
                    if (booking.getRefundStatus() == RefundStatus.PENDING) {
                        booking.markRefunded(clock.instant().truncatedTo(ChronoUnit.MICROS));
                        bookings.saveAndFlush(booking);
                        log.info("Booking {} refunded", bookingId);
                    }
                });
                return;
            } catch (OptimisticLockingFailureException e) {
                if (attempt == 2) {
                    // Still PENDING: the retry job will call the (idempotent) refund again and record it
                    log.warn("Could not record the refund of booking {} (concurrent change); will retry", bookingId);
                    return;
                }
            }
        }
    }
}
