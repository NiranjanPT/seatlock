package com.seatlock.booking.service;

import com.seatlock.booking.client.CatalogClient;
import com.seatlock.booking.config.BookingProperties;
import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.SeatStatusChanged;
import com.seatlock.booking.domain.ShowSeat;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Seat holds: the double-booking-proof core of booking-service.
 *
 * <p>A hold goes through two independent guards, and each one alone is enough to stop a second holder:
 * <ol>
 *   <li><b>Redis</b> ({@link SeatLocks}): one atomic Lua script locks all requested seats or none. This is the fast
 *       gate: of 100 people clicking the same seat, 99 are turned away here in about a millisecond, without touching
 *       PostgreSQL.</li>
 *   <li><b>PostgreSQL</b>: a conditional {@code UPDATE show_seats ... WHERE status = 'AVAILABLE'} inside a transaction.
 *       Row locks serialise racing updates, and a seat that is not free is simply not updated. This is the source of
 *       truth; it stays correct when Redis loses a key, fails over, or is down.</li>
 * </ol>
 *
 * <p>Redis is never called while a database transaction is open (a slow Redis would otherwise hold DB connections and
 * row locks). If the database step fails after Redis said yes, the Redis locks are removed again (compensation). If
 * the process crashes in between, the orphaned locks expire with their TTL.
 */
@Service
public class HoldService {

    private static final Logger log = LoggerFactory.getLogger(HoldService.class);

    /** The partial unique index behind "one active hold per user per show" (V1 migration). */
    static final String ONE_ACTIVE_HOLD_INDEX = "ux_seat_holds_one_active_per_user_show";

    private final CatalogClient catalog;
    private final ShowSnapshotRecorder snapshots;
    private final ShowSeatInitializer seatInitializer;
    private final SeatHoldRepository holds;
    private final ShowSeatRepository showSeats;
    private final SeatLocks locks;
    private final HoldCloser closer;
    private final TransactionTemplate transaction;
    private final BookingProperties properties;
    private final HoldMetrics metrics;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public HoldService(CatalogClient catalog, ShowSnapshotRecorder snapshots, ShowSeatInitializer seatInitializer,
            SeatHoldRepository holds, ShowSeatRepository showSeats, SeatLocks locks, HoldCloser closer,
            TransactionTemplate transaction, BookingProperties properties, HoldMetrics metrics,
            ApplicationEventPublisher events, Clock clock) {
        this.catalog = catalog;
        this.snapshots = snapshots;
        this.seatInitializer = seatInitializer;
        this.holds = holds;
        this.showSeats = showSeats;
        this.locks = locks;
        this.closer = closer;
        this.transaction = transaction;
        this.properties = properties;
        this.metrics = metrics;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Holds {@code requestedSeatIds} of a show for {@code userId} until {@code now + hold TTL}.
     *
     * @throws InvalidSeatsException      duplicates, too many seats, or seats the show does not have (400)
     * @throws ResourceNotFoundException  unknown show (404)
     * @throws ShowStartedException       the show has started (409)
     * @throws ActiveHoldExistsException  the user already holds seats for this show (409)
     * @throws SeatsUnavailableException  some seats are taken; lists them (409)
     */
    public SeatHold hold(UUID userId, UUID showId, List<String> requestedSeatIds) {
        try {
            SeatHold hold = placeHold(userId, showId, requestedSeatIds);
            metrics.holdRequest(HoldMetrics.Outcome.HELD);
            return hold;
        } catch (SeatsUnavailableException e) {
            metrics.holdRequest(HoldMetrics.Outcome.SEATS_UNAVAILABLE);
            throw e;
        } catch (ActiveHoldExistsException e) {
            metrics.holdRequest(HoldMetrics.Outcome.ACTIVE_HOLD_EXISTS);
            throw e;
        } catch (BookingException e) {
            metrics.holdRequest(HoldMetrics.Outcome.REJECTED);
            throw e;
        } catch (RuntimeException e) {
            metrics.holdRequest(HoldMetrics.Outcome.ERROR);
            throw e;
        }
    }

    private SeatHold placeHold(UUID userId, UUID showId, List<String> requestedSeatIds) {
        checkSeatCount(requestedSeatIds);
        ShowSeatingInfo seating = catalog.getSeating(showId);
        snapshots.record(seating);
        if (!seating.startTime().isAfter(clock.instant())) {
            throw new ShowStartedException(showId);
        }
        List<String> seatIds = inLayoutOrder(requestedSeatIds, seating);
        BigDecimal amount = price(seatIds, seating);

        seatInitializer.ensureSeats(seating);
        closeOwnExpiredHoldOrReject(userId, showId);

        // Generated here, not by the database: it is the value of the Redis locks taken before the row exists
        UUID holdId = UUID.randomUUID();
        lockInRedis(showId, seatIds, holdId);
        try {
            return transaction.execute(status -> saveHold(holdId, userId, showId, seatIds, amount));
        } catch (RuntimeException e) {
            // Compensation: the database said no (or failed), so give the Redis locks back
            locks.releaseQuietly(showId, seatIds, holdId);
            if (e instanceof DataIntegrityViolationException violation
                    && Constraints.violated(violation, ONE_ACTIVE_HOLD_INDEX)) {
                // The same user raced themselves with two requests; the other one won
                throw holds.findByUserIdAndShowIdAndStatus(userId, showId, HoldStatus.ACTIVE)
                        .map(winner -> (RuntimeException) new ActiveHoldExistsException(winner.getId()))
                        .orElse(e);
            }
            throw e;
        }
    }

    /** The user's own hold. */
    public SeatHold getHold(UUID userId, UUID showId, UUID holdId) {
        return ownHold(userId, showId, holdId);
    }

    /**
     * The user's running hold for this show, if any: ACTIVE and not yet expired. An ACTIVE hold past its expiry (the
     * sweeper has not closed it yet) counts as none, because its seats can already be taken over. Lets the seat page
     * restore a hold after a reload or in another tab; there is at most one (partial unique index).
     */
    public Optional<SeatHold> activeHold(UUID userId, UUID showId) {
        Instant now = clock.instant();
        return holds.findByUserIdAndShowIdAndStatus(userId, showId, HoldStatus.ACTIVE)
                .filter(hold -> hold.getExpiresAt().isAfter(now));
    }

    /**
     * Gives the hold's seats back. Idempotent: releasing a hold that is already released or expired succeeds.
     *
     * @throws HoldConvertedException the hold has become a booking
     */
    public void release(UUID userId, UUID showId, UUID holdId) {
        SeatHold hold = ownHold(userId, showId, holdId);
        if (hold.isActive() && !closer.release(holdId)) {
            // Lost a race (sweeper, checkout): find out how the hold ended
            hold = holds.findById(holdId).orElseThrow();
        }
        if (hold.getStatus() == HoldStatus.CONVERTED) {
            throw new HoldConvertedException(holdId);
        }
    }

    /** Every seat of the show with its current state, in layout order (front row first, left to right). */
    public List<ShowSeat> seatMap(UUID showId) {
        ShowSeatingInfo seating = catalog.getSeating(showId);
        snapshots.record(seating);
        seatInitializer.ensureSeats(seating);
        Map<String, ShowSeat> bySeatId = showSeats.findByShowId(showId).stream()
                .collect(Collectors.toMap(ShowSeat::getSeatId, Function.identity()));
        return seating.seats().stream().map(seat -> bySeatId.get(seat.seatId())).toList();
    }

    // ------------------------------------------------------------------------------------------------ hold steps

    private void checkSeatCount(List<String> seatIds) {
        Set<String> distinct = new HashSet<>(seatIds);
        if (distinct.size() != seatIds.size()) {
            throw new InvalidSeatsException("Each seat may appear only once");
        }
        if (seatIds.size() > properties.maxSeatsPerHold()) {
            throw new InvalidSeatsException("At most " + properties.maxSeatsPerHold() + " seats can be held at once");
        }
    }

    /** Checks every seat exists in the show's layout and returns them in layout order (stable ids and responses). */
    private static List<String> inLayoutOrder(List<String> seatIds, ShowSeatingInfo seating) {
        Map<String, Integer> position = new LinkedHashMap<>();
        List<SeatInfo> layout = seating.seats();
        for (int i = 0; i < layout.size(); i++) {
            position.put(layout.get(i).seatId(), i);
        }
        List<String> unknown = seatIds.stream().filter(id -> !position.containsKey(id)).sorted().toList();
        if (!unknown.isEmpty()) {
            throw new InvalidSeatsException("Not seats of this show: " + String.join(", ", unknown));
        }
        return seatIds.stream().sorted(Comparator.comparing(position::get)).toList();
    }

    private static BigDecimal price(List<String> seatIds, ShowSeatingInfo seating) {
        Map<String, SeatInfo> byId = seating.seats().stream()
                .collect(Collectors.toMap(SeatInfo::seatId, Function.identity()));
        return seatIds.stream()
                .map(id -> seating.prices().get(byId.get(id).category()))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * One active hold per user per show. A hold whose time is up but which the sweeper has not reached yet does not
     * count: it is expired right here, so the user is not blocked for up to one sweeper interval.
     */
    private void closeOwnExpiredHoldOrReject(UUID userId, UUID showId) {
        holds.findByUserIdAndShowIdAndStatus(userId, showId, HoldStatus.ACTIVE).ifPresent(existing -> {
            if (!existing.isExpiredAt(clock.instant())) {
                throw new ActiveHoldExistsException(existing.getId());
            }
            closer.expire(existing.getId());
        });
    }

    /**
     * Layer 1. A conflict ends the request with 409 before PostgreSQL is touched. If Redis itself is unreachable the
     * hold continues on layer 2 alone (fail open): the database check is sufficient for correctness, Redis only
     * makes contention cheap, so a Redis outage should not stop people from booking.
     */
    private void lockInRedis(UUID showId, List<String> seatIds, UUID holdId) {
        List<String> taken;
        try {
            taken = locks.acquireAll(showId, seatIds, holdId, properties.holdTtl());
        } catch (DataAccessException e) {
            log.warn("Redis unavailable; holding seats {} of show {} with the database check only: {}", seatIds,
                    showId, e.getMessage());
            metrics.redisFallback();
            return;
        }
        if (!taken.isEmpty()) {
            throw new SeatsUnavailableException(taken);
        }
    }

    /**
     * Layer 2, inside one transaction: insert the hold, then take the seats only where they are still free. If fewer
     * rows were updated than seats requested, something else holds a seat: throwing rolls back the hold row and every
     * seat this transaction already took, so a hold is never partial.
     */
    private SeatHold saveHold(UUID holdId, UUID userId, UUID showId, List<String> seatIds, BigDecimal amount) {
        // Read the clock only now, after Redis accepted the locks, so the DB expiry is not earlier than the locks'.
        // (Either order would still be safe, see the README.) Microseconds: what PostgreSQL stores, so the response
        // and later reads show the same instant.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Instant expiresAt = now.plus(properties.holdTtl());
        SeatHold hold = holds.save(new SeatHold(holdId, userId, showId, seatIds, amount, expiresAt));

        int taken = showSeats.holdSeats(showId, seatIds, holdId, userId, expiresAt, now);
        if (taken != seatIds.size()) {
            List<String> unavailable = showSeats.findByShowIdAndSeatIdIn(showId, seatIds).stream()
                    .filter(seat -> !holdId.equals(seat.getHoldId()))
                    .map(ShowSeat::getSeatId)
                    .sorted(Comparator.comparing(seatIds::indexOf))
                    .toList();
            log.info("Database refused seats {} of show {} that Redis allowed (lost lock or Redis down)",
                    unavailable, showId);
            throw new SeatsUnavailableException(unavailable);
        }
        // Live update; SeatEventPublisher sends it only once this transaction has committed
        events.publishEvent(SeatStatusChanged.held(hold, now));
        return hold;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** A hold of this show that belongs to {@code userId}: 404 if there is none, 403 if it is someone else's. */
    private SeatHold ownHold(UUID userId, UUID showId, UUID holdId) {
        SeatHold hold = holds.findById(holdId)
                .filter(h -> h.getShowId().equals(showId))
                .orElseThrow(() -> new ResourceNotFoundException("Hold " + holdId + " does not exist"));
        if (!hold.getUserId().equals(userId)) {
            throw new NotHoldOwnerException(holdId);
        }
        return hold;
    }
}
