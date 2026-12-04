package com.seatlock.booking.repository;

import com.seatlock.booking.domain.IdempotencyRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code idempotency_keys}, with plain SQL: the table is a small key/value store with a status, and explicit
 * {@code INSERT}/{@code UPDATE ... WHERE status = 'IN_PROGRESS'} statements say exactly what happens. {@link JdbcClient}
 * joins the surrounding JPA transaction (same DataSource connection), so a key is recorded atomically with the
 * booking it belongs to.
 */
@Repository
public class IdempotencyKeyRepository {

    private static final String COLUMNS = "user_id, idempotency_key, request_hash, booking_id, status, "
            + "response_status, response_body";

    private final JdbcClient jdbc;

    public IdempotencyKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<IdempotencyRecord> find(UUID userId, String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM idempotency_keys WHERE user_id = ? AND idempotency_key = ?")
                .params(userId, key)
                .query(IdempotencyKeyRepository::map)
                .optional();
    }

    public Optional<IdempotencyRecord> findByBookingId(UUID bookingId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM idempotency_keys WHERE booking_id = ?")
                .param(bookingId)
                .query(IdempotencyKeyRepository::map)
                .optional();
    }

    /**
     * Records a new key as IN_PROGRESS. A concurrent request with the same key makes this fail on the primary key
     * ({@code DuplicateKeyException}), rolling back that request's whole transaction, booking included.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(UUID userId, String key, String requestHash, UUID bookingId, Instant now) {
        jdbc.sql("""
                INSERT INTO idempotency_keys (user_id, idempotency_key, request_hash, booking_id, status, created_at)
                VALUES (?, ?, ?, ?, 'IN_PROGRESS', ?)
                """)
                .params(userId, key, requestHash, bookingId, utc(now))
                .update();
    }

    /**
     * Stores the final response of the booking's checkout. Only an IN_PROGRESS key changes, so the first outcome
     * written wins and a replay always returns that one.
     *
     * @return 1 if stored, 0 if there is no such key or it was already completed
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int complete(UUID bookingId, int responseStatus, String responseBody, Instant now) {
        return jdbc.sql("""
                UPDATE idempotency_keys
                   SET status = 'COMPLETED', response_status = ?, response_body = ?, completed_at = ?
                 WHERE booking_id = ? AND status = 'IN_PROGRESS'
                """)
                .params(responseStatus, responseBody, utc(now), bookingId)
                .update();
    }

    /** Housekeeping: keys are only kept for the retention period (clients retry within minutes, not days). */
    @Transactional
    public int deleteCreatedBefore(Instant before) {
        return jdbc.sql("DELETE FROM idempotency_keys WHERE created_at < ?").param(utc(before)).update();
    }

    private static IdempotencyRecord map(ResultSet rs, int row) throws SQLException {
        return new IdempotencyRecord(
                rs.getObject("user_id", UUID.class),
                rs.getString("idempotency_key"),
                rs.getString("request_hash"),
                rs.getObject("booking_id", UUID.class),
                IdempotencyRecord.Status.valueOf(rs.getString("status")),
                rs.getObject("response_status", Integer.class),
                rs.getString("response_body"));
    }

    /** pgjdbc maps {@link OffsetDateTime} to {@code timestamptz} exactly; UTC keeps it independent of the JVM zone. */
    static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
