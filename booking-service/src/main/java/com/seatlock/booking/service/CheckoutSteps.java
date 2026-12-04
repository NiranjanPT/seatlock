package com.seatlock.booking.service;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.SeatStatusChanged;
import com.seatlock.booking.domain.ShowSnapshot;
import com.seatlock.booking.repository.BookingRepository;
import com.seatlock.booking.repository.IdempotencyKeyRepository;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.events.BookingEventType;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The local transactions of the checkout saga. {@link CheckoutService} orchestrates them; the recovery job reuses
 * {@link #compensate}. Each step is <b>one</b> database transaction and is <b>idempotent</b>: running it again
 * (a retry, a second replica, the recovery job) either does nothing or fails cleanly, never doubles anything.
 *
 * <pre>
 *  begin       booking PENDING_PAYMENT + idempotency key IN_PROGRESS              (unique hold_id, key PK)
 *  [payment]   outside any transaction                                            (idempotent per booking id)
 *  confirm     hold CONVERTED, seats BOOKED, booking CONFIRMED, outbox, key done  (@Version on hold and booking)
 *  compensate  booking FAILED (+ refund PENDING), hold RELEASED + seats free,
 *              outbox, key done                                                   (no-op unless still pending)
 * </pre>
 */
@Component
public class CheckoutSteps {

    private static final Logger log = LoggerFactory.getLogger(CheckoutSteps.class);

    /** Unique index: one booking per hold (V2). */
    static final String ONE_BOOKING_PER_HOLD = "ux_bookings_hold";

    private static final int COMPENSATE_ATTEMPTS = 3;

    private final BookingRepository bookings;
    private final SeatHoldRepository holds;
    private final ShowSeatRepository showSeats;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final HoldCloser closer;
    private final SeatLocks locks;
    private final BookingEventOutbox outbox;
    private final CheckoutResponses responses;
    private final BookingMetrics metrics;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public CheckoutSteps(BookingRepository bookings, SeatHoldRepository holds, ShowSeatRepository showSeats,
            IdempotencyKeyRepository idempotencyKeys, HoldCloser closer, SeatLocks locks, BookingEventOutbox outbox,
            CheckoutResponses responses, BookingMetrics metrics, ApplicationEventPublisher events,
            TransactionTemplate transaction, Clock clock) {
        this.bookings = bookings;
        this.holds = holds;
        this.showSeats = showSeats;
        this.idempotencyKeys = idempotencyKeys;
        this.closer = closer;
        this.locks = locks;
        this.outbox = outbox;
        this.responses = responses;
        this.metrics = metrics;
        this.events = events;
        this.transaction = transaction;
        this.clock = clock;
    }

    /**
     * What {@link #begin} needs. {@code email}/{@code name} are personal data: stored on the booking for the emails,
     * never logged.
     */
    public record BeginCommand(UUID userId, String email, String name, String idempotencyKey, String requestHash,
            UUID holdId, ShowSnapshot show) {
    }

    /**
     * Step 1: checks the hold and creates the booking in PENDING_PAYMENT, together with its idempotency key.
     *
     * @throws ResourceNotFoundException    no such hold
     * @throws NotHoldOwnerException        someone else's hold
     * @throws HoldConvertedException       the hold already became a booking
     * @throws HoldNotActiveException       the hold was released or expired
     * @throws HoldExpiredException         the hold's time is up
     * @throws CheckoutInProgressException  a checkout for this hold is running
     * @throws org.springframework.dao.DataIntegrityViolationException a concurrent request with the same key or for the
     *         same hold won (primary key / unique index); the caller looks at what it created
     */
    public Booking begin(BeginCommand command) {
        return transaction.execute(status -> {
            SeatHold hold = holds.findById(command.holdId())
                    .orElseThrow(() -> new ResourceNotFoundException("Hold " + command.holdId() + " does not exist"));
            if (!hold.getUserId().equals(command.userId())) {
                throw new NotHoldOwnerException(hold.getId());
            }
            bookings.findByHoldId(hold.getId()).ifPresent(existing -> {
                throw existing.isPendingPayment()
                        ? new CheckoutInProgressException()
                        : new HoldConvertedException(hold.getId());
            });
            if (hold.getStatus() == HoldStatus.CONVERTED) {
                throw new HoldConvertedException(hold.getId());
            }
            if (!hold.isActive()) {
                throw new HoldNotActiveException(hold.getId(), hold.getStatus());
            }
            Instant now = now();
            if (hold.isExpiredAt(now)) {
                throw new HoldExpiredException(hold.getId());
            }
            Booking booking = bookings.saveAndFlush(
                    new Booking(hold, command.email(), command.name(), command.show()));
            idempotencyKeys.insert(command.userId(), command.idempotencyKey(), command.requestHash(), booking.getId(),
                    now);
            log.info("Checkout started: booking {} for hold {}", booking.getId(), hold.getId());
            return booking;
        });
    }

    /**
     * Step 3 (success): the paid booking takes its seats.
     *
     * <p>The hold's {@code @Version} decides the race with the sweeper or a release: if they changed the hold first,
     * {@code convert()} sees it is not ACTIVE, or the flush fails with an optimistic-locking exception. Seats are
     * booked with {@code WHERE hold_id = ? AND status = 'HELD'}: fewer rows than seats means a newer hold took over an
     * expired seat. In all these cases the transaction rolls back completely and the caller compensates (with a
     * refund). A hold that ran out but that nobody has touched yet is still converted: its seats are all still ours.
     *
     * @throws HoldLostException          the hold or one of its seats is gone
     * @throws BookingNotPendingException another actor (recovery) already finished the booking
     * @throws OptimisticLockingFailureException a concurrent change to the hold or the booking won the race
     */
    public Booking confirm(UUID bookingId, String paymentReference) {
        return transaction.execute(status -> {
            Booking booking = bookings.findById(bookingId).orElseThrow();
            if (!booking.isPendingPayment()) {
                throw new BookingNotPendingException(bookingId);
            }
            SeatHold hold = holds.findById(booking.getHoldId()).orElseThrow();
            if (!hold.isActive()) {
                throw new HoldLostException(hold.getId(), "it is " + hold.getStatus());
            }
            Instant now = now();
            hold.convert();
            booking.confirm(paymentReference, TicketCodes.next(), now);
            holds.saveAndFlush(hold);
            bookings.saveAndFlush(booking);

            int booked = showSeats.bookSeats(hold.getId());
            if (booked != hold.getSeatIds().size()) {
                throw new HoldLostException(hold.getId(), booked + " of " + hold.getSeatIds().size()
                        + " seats still held");
            }
            // Live seat update (sent after commit) and the Kafka event (outbox, same transaction)
            events.publishEvent(SeatStatusChanged.booked(booking.getShowId(), booking.getSeatIds(), hold.getId(),
                    now));
            outbox.record(booking, BookingEventType.CONFIRMED, now);
            completeIdempotencyKey(booking, now);

            UUID showId = hold.getShowId();
            List<String> seatIds = hold.getSeatIds();
            AfterCommit.run(() -> {
                // The DB guard now protects the BOOKED seats; the Redis locks are no longer needed
                locks.releaseQuietly(showId, seatIds, hold.getId());
                metrics.booking(BookingStatus.CONFIRMED);
                log.info("Booking {} confirmed ({} seats of show {})", bookingId, seatIds.size(), showId);
            });
            return booking;
        });
    }

    /**
     * Compensation: the booking fails and everything the saga did is undone, atomically: booking FAILED (refund
     * PENDING if money may have been taken), hold RELEASED with its seats AVAILABLE again (RELEASED live update),
     * {@code booking.failed} in the outbox, the idempotency key completed with the failure response.
     *
     * <p>Idempotent: a booking that is no longer PENDING_PAYMENT (recovery or another attempt finished it) is left
     * alone. On an optimistic-locking conflict (the sweeper closing the hold at the same moment, recovery failing the
     * booking) the whole step is retried against fresh data.
     *
     * <p>The refund itself is not made here: the caller calls {@link RefundService#refundIfOwed} after this commits.
     *
     * @return true if this call failed the booking; false if it was already finished
     */
    public boolean compensate(UUID bookingId, FailureReason reason, boolean refundOwed) {
        for (int attempt = 1; ; attempt++) {
            try {
                return Boolean.TRUE.equals(transaction.execute(status -> failBooking(bookingId, reason, refundOwed)));
            } catch (OptimisticLockingFailureException e) {
                if (attempt == COMPENSATE_ATTEMPTS) {
                    throw e;
                }
                log.debug("Compensation of booking {} raced with another change; retrying", bookingId);
            }
        }
    }

    private boolean failBooking(UUID bookingId, FailureReason reason, boolean refundOwed) {
        Booking booking = bookings.findById(bookingId).orElseThrow();
        if (!booking.isPendingPayment()) {
            return false;
        }
        Instant now = now();
        booking.fail(reason, refundOwed, now);
        bookings.saveAndFlush(booking);

        SeatHold hold = holds.findById(booking.getHoldId()).orElseThrow();
        if (hold.isActive()) {
            // Frees the seats still held by this hold and announces RELEASED; Redis cleanup after the commit
            closer.closeInTransaction(hold, HoldStatus.RELEASED);
        }
        outbox.record(booking, BookingEventType.FAILED, now);
        completeIdempotencyKey(booking, now);
        AfterCommit.run(() -> {
            metrics.booking(BookingStatus.FAILED);
            log.info("Booking {} failed: {}{}", bookingId, reason, refundOwed ? " (refund owed)" : "");
        });
        return true;
    }

    /** The response for this booking's checkout, stored so that replays of the key return it. */
    private void completeIdempotencyKey(Booking booking, Instant now) {
        CheckoutResult response = responses.forBooking(booking);
        idempotencyKeys.complete(booking.getId(), response.status(), response.body(), now);
    }

    /** Microseconds: what PostgreSQL stores, so responses and later reads agree. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
