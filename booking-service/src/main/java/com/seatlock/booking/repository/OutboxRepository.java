package com.seatlock.booking.repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transactional outbox table, {@code outbox_events}, with plain SQL (the relay's {@code FOR UPDATE SKIP LOCKED}
 * is clearest written out).
 */
@Repository
public class OutboxRepository {

    /** An unsent event as the relay needs it. {@code payload} is the JSON text. */
    public record PendingEvent(UUID id, UUID aggregateId, String topic, String eventType, String payload,
            String correlationId) {
    }

    private final JdbcClient jdbc;

    public OutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Adds an event. {@code MANDATORY}: it must be part of the transaction that makes the state change it announces;
     * that is the whole point of the outbox.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(UUID eventId, UUID aggregateId, String topic, String eventType, String payloadJson,
            String correlationId, Instant now) {
        jdbc.sql("""
                INSERT INTO outbox_events (id, aggregate_id, topic, event_type, payload, correlation_id, created_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                """)
                .params(eventId, aggregateId, topic, eventType, payloadJson, correlationId,
                        IdempotencyKeyRepository.utc(now))
                .update();
    }

    /**
     * Locks up to {@code limit} unsent events, oldest first, for the caller's transaction.
     *
     * <p>{@code FOR UPDATE SKIP LOCKED}: rows another relay (another replica) has locked are skipped instead of
     * waited for, so several relays work on disjoint batches in parallel and no event is published by two of them at
     * once. The lock lasts until the caller's transaction ends, i.e. until the rows are marked sent.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<PendingEvent> lockUnsent(int limit) {
        return jdbc.sql("""
                SELECT id, aggregate_id, topic, event_type, payload::text AS payload, correlation_id
                  FROM outbox_events
                 WHERE sent_at IS NULL
                 ORDER BY created_at, id
                 LIMIT ?
                   FOR UPDATE SKIP LOCKED
                """)
                .param(limit)
                .query((rs, n) -> new PendingEvent(
                        rs.getObject("id", UUID.class),
                        rs.getObject("aggregate_id", UUID.class),
                        rs.getString("topic"),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        rs.getString("correlation_id")))
                .list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markSent(UUID id, Instant now) {
        jdbc.sql("UPDATE outbox_events SET sent_at = ?, attempts = attempts + 1 WHERE id = ?")
                .params(IdempotencyKeyRepository.utc(now), id)
                .update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markFailed(UUID id, String error) {
        String truncated = error == null ? null : error.substring(0, Math.min(error.length(), 500));
        jdbc.sql("UPDATE outbox_events SET attempts = attempts + 1, last_error = ? WHERE id = ?")
                .params(truncated, id)
                .update();
    }

    /** For the outbox-pending gauge: events written but not yet published (a growing number means Kafka trouble). */
    public long countUnsent() {
        return jdbc.sql("SELECT count(*) FROM outbox_events WHERE sent_at IS NULL").query(Long.class).single();
    }

    /**
     * For the outbox-age gauge: seconds since the oldest unpublished event was written, 0 when there is none. The count
     * alone cannot tell "busy" (many fresh events, draining) from "stuck" (one event that never leaves); the age can,
     * so it is what the OutboxBacklogOld alert watches. The database's own clock on both sides of the subtraction,
     * floored at 0 (an event stamped by a JVM clock slightly ahead must not show a negative age). min(created_at) is
     * served by the partial index ix_outbox_unsent (created_at, id) WHERE sent_at IS NULL.
     */
    public double oldestUnsentAgeSeconds() {
        return jdbc.sql("""
                SELECT GREATEST(0, COALESCE(EXTRACT(EPOCH FROM now() - min(created_at)), 0))
                FROM outbox_events WHERE sent_at IS NULL""")
                .query(Double.class).single();
    }

    /** Housekeeping: published events are only kept for a while (for debugging and replays). */
    @Transactional
    public int deleteSentBefore(Instant before) {
        return jdbc.sql("DELETE FROM outbox_events WHERE sent_at < ?")
                .param(IdempotencyKeyRepository.utc(before))
                .update();
    }
}
