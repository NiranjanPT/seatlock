package com.seatlock.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

/**
 * "User U holds these seats of show S until {@code expiresAt}" (CLAUDE.md decision 2). Schema:
 * V1__create_seat_holds_and_show_seats.sql.
 *
 * <p>State changes ({@link #release()}, {@link #expire()}, {@link #convert()}) go through this entity, so {@code @Version}
 * decides races between them: a user's release, the sweeper on another replica and checkout can all try to close
 * the same hold at once, and Hibernate's {@code UPDATE ... WHERE id = ? AND version = ?} lets exactly one win. The
 * losers get an optimistic-locking exception and treat the hold as already closed.
 */
@Entity
@Table(name = "seat_holds")
public class SeatHold {

    /**
     * Assigned by the service, not generated on insert: the id is also the value of the hold's Redis locks, which are
     * taken before this row is written.
     */
    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "show_id", nullable = false, updatable = false)
    private UUID showId;

    /** The seats, kept after the hold ends so release/expiry know which Redis keys to delete. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "seat_ids", nullable = false, updatable = false, columnDefinition = "varchar(8)[]")
    private List<String> seatIds = new ArrayList<>();

    /** Sum of the seats' category prices when the hold was made, in INR. */
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private HoldStatus status;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * A wrapper type on purpose: {@code null} tells Spring Data that this entity with an assigned id is new, so
     * {@code save()} inserts it straight away instead of first SELECTing to check whether it exists.
     */
    @Version
    private Long version;

    /** For JPA only. */
    protected SeatHold() {
    }

    public SeatHold(UUID id, UUID userId, UUID showId, List<String> seatIds, BigDecimal amount, Instant expiresAt) {
        this.id = id;
        this.userId = userId;
        this.showId = showId;
        this.seatIds = new ArrayList<>(seatIds);
        this.amount = amount;
        this.expiresAt = expiresAt;
        this.status = HoldStatus.ACTIVE;
    }

    public boolean isActive() {
        return status == HoldStatus.ACTIVE;
    }

    /** True once the hold's time is up, whether or not the sweeper has marked it {@code EXPIRED} yet. */
    public boolean isExpiredAt(Instant now) {
        return !expiresAt.isAfter(now);
    }

    /** The user gives the seats back. */
    public void release() {
        requireActive();
        status = HoldStatus.RELEASED;
    }

    /** Time ran out. */
    public void expire() {
        requireActive();
        status = HoldStatus.EXPIRED;
    }

    /**
     * Checkout succeeded: the seats now belong to a booking. Like release and expiry, this is decided by
     * {@code @Version}, so of a checkout and a concurrent sweep/release exactly one changes the hold.
     */
    public void convert() {
        requireActive();
        status = HoldStatus.CONVERTED;
    }

    private void requireActive() {
        if (status != HoldStatus.ACTIVE) {
            throw new IllegalStateException("Hold " + id + " is " + status + ", not ACTIVE");
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getShowId() {
        return showId;
    }

    public List<String> getSeatIds() {
        return List.copyOf(seatIds);
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public HoldStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Long getVersion() {
        return version;
    }
}
