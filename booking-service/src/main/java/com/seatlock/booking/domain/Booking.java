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
 * A booking made from a hold at checkout. Schema: V2__create_bookings.sql + V3__checkout_outbox_idempotency.sql.
 *
 * <p><b>Every state change goes through this entity and its {@code @Version}.</b> The request thread confirming a
 * payment, the recovery job abandoning a stuck checkout on another replica, a compensation and a cancellation can all
 * try to change the same row; each one loads the booking, calls one of the methods below (which refuse illegal
 * transitions) and flushes. Hibernate's {@code UPDATE ... WHERE id = ? AND version = ?} lets exactly one of two
 * concurrent writers through; the other gets an optimistic-locking exception, re-reads, and sees the winner's result.
 * There are deliberately no bulk {@code UPDATE bookings SET status = ...} queries that would bypass this.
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

    /** From the JWT at checkout (CLAUDE.md decision 5), for emails. Personal data: never log it. */
    @Column(name = "user_email", nullable = false, updatable = false, length = 254)
    private String userEmail;

    /** From the JWT at checkout. Personal data: never log it. */
    @Column(name = "user_name", nullable = false, updatable = false, length = 100)
    private String userName;

    @Column(name = "show_id", nullable = false, updatable = false)
    private UUID showId;

    /** Unique: one booking per hold, so a retried checkout cannot book twice. */
    @Column(name = "hold_id", nullable = false, updatable = false)
    private UUID holdId;

    /** In layout order (copied from the hold). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "seat_ids", nullable = false, updatable = false, columnDefinition = "varchar(8)[]")
    private List<String> seatIds = new ArrayList<>();

    /** In INR, from the hold. */
    @Column(nullable = false, precision = 10, scale = 2, updatable = false)
    private BigDecimal amount;

    // ---- show snapshot (catalog at checkout time)
    @Column(name = "movie_id", nullable = false, updatable = false)
    private UUID movieId;

    @Column(name = "movie_title", nullable = false, updatable = false)
    private String movieTitle;

    @Column(name = "theatre_name", nullable = false, updatable = false)
    private String theatreName;

    @Column(name = "screen_name", nullable = false, updatable = false, length = 100)
    private String screenName;

    @Column(nullable = false, updatable = false, length = 100)
    private String city;

    @Column(name = "show_start_time", nullable = false, updatable = false)
    private Instant showStartTime;

    // ---- state
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BookingStatus status;

    @Column(name = "payment_reference", length = 100)
    private String paymentReference;

    @Column(name = "ticket_code", length = 19)
    private String ticketCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "failure_reason", length = 30)
    private FailureReason failureReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "refund_status", nullable = false, length = 10)
    private RefundStatus refundStatus;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    @Version
    private long version;

    /** For JPA only. */
    protected Booking() {
    }

    /** A new booking for {@code hold}, waiting for payment. */
    public Booking(SeatHold hold, String userEmail, String userName, ShowSnapshot show) {
        this.userId = hold.getUserId();
        this.userEmail = userEmail;
        this.userName = userName;
        this.showId = hold.getShowId();
        this.holdId = hold.getId();
        this.seatIds = new ArrayList<>(hold.getSeatIds());
        this.amount = hold.getAmount();
        this.movieId = show.movieId();
        this.movieTitle = show.movieTitle();
        this.theatreName = show.theatreName();
        this.screenName = show.screenName();
        this.city = show.city();
        this.showStartTime = show.startTime();
        this.status = BookingStatus.PENDING_PAYMENT;
        this.refundStatus = RefundStatus.NONE;
    }

    // ------------------------------------------------------------------------------------------------ transitions

    /** Payment approved and seats booked. */
    public void confirm(String paymentReference, String ticketCode, Instant now) {
        require(BookingStatus.PENDING_PAYMENT);
        this.status = BookingStatus.CONFIRMED;
        this.paymentReference = paymentReference;
        this.ticketCode = ticketCode;
        this.confirmedAt = now;
    }

    /**
     * Checkout did not complete.
     *
     * @param refundOwed true if money may have been taken (approved payment, unknown payment outcome): the refund is
     *                   recorded as PENDING in this same transaction
     */
    public void fail(FailureReason reason, boolean refundOwed, Instant now) {
        require(BookingStatus.PENDING_PAYMENT);
        this.status = BookingStatus.FAILED;
        this.failureReason = reason;
        this.failedAt = now;
        if (refundOwed) {
            this.refundStatus = RefundStatus.PENDING;
        }
    }

    /** The user cancels a confirmed booking: the seats go back on sale and the money is owed back. */
    public void cancel(Instant now) {
        require(BookingStatus.CONFIRMED);
        this.status = BookingStatus.CANCELLED;
        this.cancelledAt = now;
        this.refundStatus = RefundStatus.PENDING;
    }

    /**
     * Records (again) that money must go back, for a booking that is already finished without being CONFIRMED. Used
     * by the thread that holds an approved charge it could not confirm: the recovery job may have failed the booking
     * and "refunded" it before that charge even existed (a no-op at the provider), so the obligation is re-asserted.
     */
    public void oweRefund() {
        if (status == BookingStatus.CONFIRMED || status == BookingStatus.PENDING_PAYMENT) {
            throw new IllegalStateException("Booking " + id + " is " + status + ": no refund is owed");
        }
        this.refundStatus = RefundStatus.PENDING;
        this.refundedAt = null;
    }

    /** The payment provider confirmed the refund. */
    public void markRefunded(Instant now) {
        if (refundStatus != RefundStatus.PENDING) {
            throw new IllegalStateException("Booking " + id + " has refund status " + refundStatus + ", not PENDING");
        }
        this.refundStatus = RefundStatus.REFUNDED;
        this.refundedAt = now;
    }

    public boolean isPendingPayment() {
        return status == BookingStatus.PENDING_PAYMENT;
    }

    public boolean isOwnedBy(UUID user) {
        return userId.equals(user);
    }

    private void require(BookingStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Booking " + id + " is " + status + ", not " + expected);
        }
    }

    // ------------------------------------------------------------------------------------------------ getters

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getUserEmail() {
        return userEmail;
    }

    public String getUserName() {
        return userName;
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

    public UUID getMovieId() {
        return movieId;
    }

    public String getMovieTitle() {
        return movieTitle;
    }

    public String getTheatreName() {
        return theatreName;
    }

    public String getScreenName() {
        return screenName;
    }

    public String getCity() {
        return city;
    }

    public Instant getShowStartTime() {
        return showStartTime;
    }

    public BookingStatus getStatus() {
        return status;
    }

    public String getPaymentReference() {
        return paymentReference;
    }

    public String getTicketCode() {
        return ticketCode;
    }

    public FailureReason getFailureReason() {
        return failureReason;
    }

    public RefundStatus getRefundStatus() {
        return refundStatus;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public Instant getFailedAt() {
        return failedAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public Instant getRefundedAt() {
        return refundedAt;
    }

    public long getVersion() {
        return version;
    }
}
