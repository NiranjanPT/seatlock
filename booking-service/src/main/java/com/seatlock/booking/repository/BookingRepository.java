package com.seatlock.booking.repository;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.RefundStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Bookings. Only reads here: every state change loads the entity and saves it, so {@code @Version} applies (see
 * {@link Booking}).
 */
public interface BookingRepository extends JpaRepository<Booking, UUID> {

    Optional<Booking> findByHoldId(UUID holdId);

    /** "My bookings": newest first (index {@code ix_bookings_user_created}). */
    Page<Booking> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    /** Stale-checkout recovery: bookings in {@code status} created before {@code before}, oldest first. */
    @Query("SELECT b.id FROM Booking b WHERE b.status = :status AND b.createdAt < :before ORDER BY b.createdAt")
    List<UUID> findIdsByStatusCreatedBefore(@Param("status") BookingStatus status, @Param("before") Instant before,
            Limit limit);

    /** Refund retry: refunds owed whose booking was last changed before {@code before}, oldest first. */
    @Query("SELECT b.id FROM Booking b WHERE b.refundStatus = :refundStatus AND b.updatedAt < :before"
            + " ORDER BY b.updatedAt")
    List<UUID> findIdsByRefundStatusUpdatedBefore(@Param("refundStatus") RefundStatus refundStatus,
            @Param("before") Instant before, Limit limit);

    /** For the refunds-pending gauge. */
    long countByRefundStatus(RefundStatus refundStatus);
}
