package com.seatlock.booking.service;

import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.config.BookingProperties;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.SeatStatusChanged;
import com.seatlock.booking.repository.BookingRepository;
import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Bookings after checkout: reading them (owner or admin) and cancelling them (owner). */
@Service
public class BookingService {

    private static final Logger log = LoggerFactory.getLogger(BookingService.class);

    private final BookingRepository bookings;
    private final ShowSeatRepository showSeats;
    private final BookingEventOutbox outbox;
    private final RefundService refunds;
    private final BookingMetrics metrics;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final BookingProperties properties;
    private final Clock clock;

    public BookingService(BookingRepository bookings, ShowSeatRepository showSeats, BookingEventOutbox outbox,
            RefundService refunds, BookingMetrics metrics, ApplicationEventPublisher events,
            TransactionTemplate transaction, BookingProperties properties, Clock clock) {
        this.bookings = bookings;
        this.showSeats = showSeats;
        this.outbox = outbox;
        this.refunds = refunds;
        this.metrics = metrics;
        this.events = events;
        this.transaction = transaction;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @throws ResourceNotFoundException no such booking (404)
     * @throws NotBookingOwnerException  someone else's booking and the caller is not an ADMIN (403)
     */
    public Booking get(AuthenticatedUser user, UUID bookingId) {
        Booking booking = find(bookingId);
        if (!booking.isOwnedBy(user.id()) && user.role() != Role.ADMIN) {
            throw new NotBookingOwnerException(bookingId);
        }
        return booking;
    }

    /** The user's bookings, newest first. */
    public Page<Booking> mine(UUID userId, int page, int size) {
        return bookings.findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size));
    }

    /**
     * The owner cancels a confirmed booking, up to {@code cancel-cutoff} before the show. In one transaction: booking
     * CANCELLED with a refund owed, its seats AVAILABLE again (RELEASED live update), {@code booking.cancelled} in the
     * outbox. The refund is made after the commit (and retried by the recovery job if the provider fails).
     *
     * <p>Idempotent: cancelling a cancelled booking returns it unchanged. Two concurrent cancels: {@code @Version}
     * lets one win; the other retries, sees CANCELLED and returns it.
     *
     * @throws NotBookingOwnerException       not the owner (403; admins cannot cancel on a user's behalf)
     * @throws BookingNotCancellableException not CONFIRMED (409)
     * @throws CancellationClosedException    past the cutoff (409)
     */
    public Booking cancel(AuthenticatedUser user, UUID bookingId) {
        for (int attempt = 1; ; attempt++) {
            try {
                transaction.executeWithoutResult(status -> cancelInTransaction(user, bookingId));
                refunds.refundIfOwed(bookingId);
                // Re-read: the refund (if it went through) changed the booking after the cancel committed
                return find(bookingId);
            } catch (OptimisticLockingFailureException e) {
                if (attempt == 2) {
                    throw e;
                }
            }
        }
    }

    private void cancelInTransaction(AuthenticatedUser user, UUID bookingId) {
        Booking booking = find(bookingId);
        if (!booking.isOwnedBy(user.id())) {
            throw new NotBookingOwnerException(bookingId);
        }
        if (booking.getStatus() == BookingStatus.CANCELLED) {
            return;
        }
        if (booking.getStatus() != BookingStatus.CONFIRMED) {
            throw new BookingNotCancellableException(bookingId, booking.getStatus());
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (!now.isBefore(booking.getShowStartTime().minus(properties.cancelCutoff()))) {
            throw new CancellationClosedException(bookingId, properties.cancelCutoff());
        }
        booking.cancel(now);
        bookings.saveAndFlush(booking);

        List<String> freed = showSeats.freeBookedSeats(booking.getHoldId());
        if (!freed.isEmpty()) {
            List<String> inLayoutOrder = booking.getSeatIds().stream().filter(freed::contains).toList();
            events.publishEvent(SeatStatusChanged.released(booking.getShowId(), inLayoutOrder, booking.getHoldId(),
                    now));
        }
        outbox.record(booking, BookingEventType.CANCELLED, now);
        AfterCommit.run(() -> {
            metrics.booking(BookingStatus.CANCELLED);
            log.info("Booking {} cancelled ({} seats released)", bookingId, freed.size());
        });
    }

    private Booking find(UUID bookingId) {
        return bookings.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking " + bookingId + " does not exist"));
    }
}
