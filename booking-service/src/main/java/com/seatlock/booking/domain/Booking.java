package com.seatlock.booking.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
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
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

/**
 * A booking made from a hold at checkout. Schema: V2__create_bookings.sql. P3 only defines it; the checkout saga
 * (P5) creates and moves bookings through {@link BookingStatus}.
 */
@Entity
@Table(name = "bookings")
public class Booking {

    /** UUIDv7: time-ordered, so inserts append to the primary-key B-tree. */
    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "show_id", nullable = false, updatable = false)
    private UUID showId;

    /** Unique: one booking per hold, so a retried checkout cannot book twice. */
    @Column(name = "hold_id", nullable = false, updatable = false)
    private UUID holdId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "seat_ids", nullable = false, updatable = false, columnDefinition = "varchar(8)[]")
    private List<String> seatIds = new ArrayList<>();

    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status;

    @Column(name = "payment_reference", length = 100)
    private String paymentReference;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    /** For JPA only. */
    protected Booking() {
    }

    /** A new booking for a hold, waiting for payment. */
    public Booking(UUID userId, UUID showId, UUID holdId, List<String> seatIds, BigDecimal amount) {
        this.userId = userId;
        this.showId = showId;
        this.holdId = holdId;
        this.seatIds = new ArrayList<>(seatIds);
        this.amount = amount;
        this.status = BookingStatus.PENDING;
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

    public UUID getHoldId() {
        return holdId;
    }

    public List<String> getSeatIds() {
        return List.copyOf(seatIds);
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public String getPaymentReference() {
        return paymentReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public long getVersion() {
        return version;
    }
}
