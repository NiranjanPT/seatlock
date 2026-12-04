package com.seatlock.booking.repository;

import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatHold;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SeatHoldRepository extends JpaRepository<SeatHold, UUID> {

    /** The user's hold for a show in the given state (at most one ACTIVE, guaranteed by a unique partial index). */
    Optional<SeatHold> findByUserIdAndShowIdAndStatus(UUID userId, UUID showId, HoldStatus status);

    /** The sweeper's work list: holds in {@code status} whose time is up, oldest first. */
    List<SeatHold> findByStatusAndExpiresAtLessThanEqualOrderByExpiresAt(HoldStatus status, Instant now, Limit limit);

    /** For the active-holds gauge: holds in {@code status} that are still running at {@code now}. */
    long countByStatusAndExpiresAtAfter(HoldStatus status, Instant now);
}
