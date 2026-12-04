package com.seatlock.booking.service;

import com.seatlock.booking.config.BookingProperties;
import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.repository.SeatHoldRepository;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/**
 * Releases holds whose time is up: marks them EXPIRED and frees their seats in PostgreSQL, then deletes their Redis
 * locks (usually already gone by TTL). Run every few seconds by {@link HoldSweepScheduler}.
 *
 * <p><b>Safe on several replicas at once, without a distributed lock (no ShedLock):</b> every replica may pick the
 * same expired hold, but each hold is closed in its own transaction through {@link HoldCloser}, whose
 * {@code @Version} check lets exactly one replica win; the others get "already closed" and move on. Seat updates are
 * conditional ({@code WHERE hold_id = ? AND status = 'HELD'}) and Redis deletes are compare-and-delete, so repeating
 * the work is harmless. The cost is some duplicate reads, which is fine at this scale. (With many replicas,
 * {@code SELECT ... FOR UPDATE SKIP LOCKED} would split the work instead.)
 *
 * <p>The sweeper is not needed for correctness of new holds: a seat whose hold has expired is already treated as free
 * by {@code ShowSeatRepository.holdSeats}. It keeps the seat map and the hold statuses accurate.
 */
@Component
public class HoldSweeper {

    private static final Logger log = LoggerFactory.getLogger(HoldSweeper.class);

    private final SeatHoldRepository holds;
    private final HoldCloser closer;
    private final BookingProperties properties;
    private final Clock clock;

    public HoldSweeper(SeatHoldRepository holds, HoldCloser closer, BookingProperties properties, Clock clock) {
        this.holds = holds;
        this.closer = closer;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Expires up to one batch of holds whose time is up, oldest first.
     *
     * @return how many holds this call expired (others may have been expired concurrently elsewhere)
     */
    public int sweepExpiredHolds() {
        List<SeatHold> due = holds.findByStatusAndExpiresAtLessThanEqualOrderByExpiresAt(HoldStatus.ACTIVE,
                clock.instant(), Limit.of(properties.sweeper().batchSize()));
        int expired = 0;
        for (SeatHold hold : due) {
            try {
                if (closer.expire(hold.getId())) {
                    expired++;
                }
            } catch (RuntimeException e) {
                // One failing hold must not stop the rest; it is retried on the next run
                log.warn("Could not expire hold {}: {}", hold.getId(), e.getMessage());
            }
        }
        if (expired > 0) {
            log.info("Sweeper expired {} hold(s)", expired);
        }
        return expired;
    }
}
