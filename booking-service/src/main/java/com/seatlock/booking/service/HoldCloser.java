package com.seatlock.booking.service;

import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.SeatStatusChanged;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.booking.repository.ShowSeatRepository;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ends an ACTIVE hold, as RELEASED (the user let go) or EXPIRED (time ran out), and frees its seats. Shared by the
 * release endpoint, the sweeper and the "user's own stale hold" path of {@link HoldService}, so all three behave the
 * same way.
 *
 * <p>Order: first the database, in one transaction (hold status + seats), then, after the commit, the Redis locks and
 * the live update (RELEASED/EXPIRED) for the seats that were freed. {@link #closeInTransaction} does the same inside
 * a caller's transaction (checkout compensation), with the after-commit work deferred to that transaction's commit.
 * If the process dies between the two, the locks still expire at the end of their TTL; the database is already right.
 *
 * <p><b>Safe under races</b> (user releases while the sweeper on another replica expires, or P5 converts):
 * <ul>
 *   <li>The hold's state change is checked by {@code @Version}: of two transactions that read the same ACTIVE hold,
 *       only the first one's {@code UPDATE ... WHERE version = ?} matches; the second gets an optimistic-locking
 *       failure and reports "already closed".</li>
 *   <li>Seats are freed with {@code WHERE hold_id = ? AND status = 'HELD'}, so seats that a newer hold has already
 *       taken over are untouched.</li>
 *   <li>Redis keys are deleted by compare-and-delete, so a newer hold's lock survives.</li>
 * </ul>
 */
@Component
public class HoldCloser {

    private static final Logger log = LoggerFactory.getLogger(HoldCloser.class);

    private final SeatHoldRepository holds;
    private final ShowSeatRepository showSeats;
    private final SeatLocks locks;
    private final TransactionTemplate transaction;
    private final HoldMetrics metrics;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public HoldCloser(SeatHoldRepository holds, ShowSeatRepository showSeats, SeatLocks locks,
            TransactionTemplate transaction, HoldMetrics metrics, ApplicationEventPublisher events, Clock clock) {
        this.holds = holds;
        this.showSeats = showSeats;
        this.locks = locks;
        this.transaction = transaction;
        this.metrics = metrics;
        this.events = events;
        this.clock = clock;
    }

    /** The user gives the seats back. */
    public boolean release(UUID holdId) {
        return close(holdId, HoldStatus.RELEASED);
    }

    /** Time ran out (only if it really has). */
    public boolean expire(UUID holdId) {
        return close(holdId, HoldStatus.EXPIRED);
    }

    /**
     * @return true if this call closed the hold; false if it was not ACTIVE (any more), e.g. because another replica,
     *         the user or checkout got there first
     */
    private boolean close(UUID holdId, HoldStatus outcome) {
        try {
            Boolean closed = transaction.execute(status -> {
                SeatHold hold = holds.findById(holdId).orElse(null);
                if (hold == null || !hold.isActive()
                        || (outcome == HoldStatus.EXPIRED && !hold.isExpiredAt(clock.instant()))) {
                    return false;
                }
                closeInTransaction(hold, outcome);
                return true;
            });
            return Boolean.TRUE.equals(closed);
        } catch (OptimisticLockingFailureException e) {
            log.debug("Hold {} was closed concurrently by another request or replica", holdId);
            return false;
        }
    }

    /**
     * Closes an ACTIVE hold as part of the caller's transaction: checkout's compensation uses this so that "booking
     * FAILED" and "hold RELEASED + seats free" commit together or not at all.
     *
     * <p>The Redis compare-and-delete, the metric and the log line run only after that transaction commits.
     *
     * @throws org.springframework.dao.OptimisticLockingFailureException another transaction changed the hold since it
     *         was loaded (the caller's transaction is then rolled back)
     * @throws IllegalStateException the hold is not ACTIVE, or no transaction is active
     */
    public void closeInTransaction(SeatHold hold, HoldStatus outcome) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("closeInTransaction needs the caller's transaction");
        }
        if (outcome == HoldStatus.EXPIRED) {
            hold.expire();
        } else {
            hold.release();
        }
        // Flush now: UPDATE seat_holds ... WHERE id = ? AND version = ? fails here if we lost a race
        holds.saveAndFlush(hold);
        List<String> freed = showSeats.releaseSeats(hold.getId());
        announce(hold, freed, outcome);
        UUID holdId = hold.getId();
        UUID showId = hold.getShowId();
        List<String> seatIds = hold.getSeatIds();
        AfterCommit.run(() -> {
            locks.releaseQuietly(showId, seatIds, holdId);
            metrics.holdClosed(outcome);
            log.info("Hold {} {} ({} seats of show {})", holdId, outcome.name().toLowerCase(), seatIds.size(), showId);
        });
    }

    /**
     * Live update for the seats that really became AVAILABLE (in layout order). Seats a newer hold already took over
     * are not mentioned: for them nothing changed. Published inside the transaction, sent only after it commits
     * ({@link SeatEventPublisher}).
     */
    private void announce(SeatHold hold, List<String> freed, HoldStatus outcome) {
        if (freed.isEmpty()) {
            return;
        }
        List<String> inLayoutOrder = hold.getSeatIds().stream().filter(freed::contains).toList();
        // Microseconds, like the timestamps PostgreSQL stores and the HELD update carries
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        events.publishEvent(outcome == HoldStatus.EXPIRED
                ? SeatStatusChanged.expired(hold, inLayoutOrder, now)
                : SeatStatusChanged.released(hold, inLayoutOrder, now));
    }
}
