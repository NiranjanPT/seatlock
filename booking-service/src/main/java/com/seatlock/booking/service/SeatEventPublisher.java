package com.seatlock.booking.service;

import com.seatlock.booking.api.dto.SeatUpdateMessage;
import com.seatlock.booking.domain.SeatStatusChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

/**
 * Step 1 of a live update: after the database transaction that changed seats has <b>committed</b>, publish the change
 * on the Redis channel {@value #CHANNEL}. Every booking-service replica, this one included, receives it there and
 * pushes it to its own WebSocket clients ({@link SeatEventBroadcaster}).
 *
 * <p><b>Why AFTER_COMMIT:</b> published any earlier, a hold that then rolls back (a seat was taken after all, a
 * constraint failed) would already have been shown to every client as HELD. After the commit, what clients see is
 * what the database says. (The opposite risk, a crash right after the commit, loses one live update; clients still
 * load the true seat map when they open or reconnect. A transactional outbox would close that gap; for a UI hint it is
 * not worth it, while P5's Kafka events do get one.)
 *
 * <p><b>A failed publish never fails the request:</b> the seats are already held in the database, so the user gets
 * their 201. The failure is logged and counted ({@code seatlock_seat_events_publish_failures_total}). Spring would
 * otherwise pass an exception from an after-commit listener up to the caller.
 *
 * <p><b>Synchronous, on the committing thread:</b> keeps one request's events in order and is cheap (one Redis
 * PUBLISH). A hung Redis would add its 2 s timeout to the request, so the publish goes through {@link RedisGuard}: once
 * the circuit breaker has opened, updates are skipped at once (logged and counted as failures).
 */
@Component
public class SeatEventPublisher {

    /** The Redis pub/sub channel shared by all replicas. */
    public static final String CHANNEL = "seat-events";

    private static final Logger log = LoggerFactory.getLogger(SeatEventPublisher.class);

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;
    private final LiveUpdateMetrics metrics;
    private final RedisGuard guard;

    public SeatEventPublisher(StringRedisTemplate redis, JsonMapper jsonMapper, LiveUpdateMetrics metrics,
            RedisGuard guard) {
        this.redis = redis;
        this.jsonMapper = jsonMapper;
        this.metrics = metrics;
        this.guard = guard;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSeatStatusChanged(SeatStatusChanged event) {
        try {
            String message = jsonMapper.writeValueAsString(SeatUpdateMessage.from(event));
            guard.run(() -> redis.convertAndSend(CHANNEL, message));
            metrics.seatEventPublished(event.type());
        } catch (RuntimeException e) {
            log.warn("Could not publish seat update {} {} of show {} (live clients miss it): {}", event.type(),
                    event.seatIds(), event.showId(), e.toString());
            metrics.seatEventPublishFailed();
        }
    }
}
