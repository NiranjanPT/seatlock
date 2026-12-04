package com.seatlock.booking.repository;

import com.seatlock.booking.domain.ShowSeat;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Seat state per show. State changes are <b>conditional SQL updates</b>: they only touch rows that are still in the
 * expected state, and the caller compares the returned row count with what it asked for. PostgreSQL locks each row it
 * updates, so two transactions racing for one seat are serialised and the second sees the first one's result. That
 * is what keeps the database correct even when Redis lets two requests through (a lost key, a failover, Redis down).
 *
 * <p>Each update also bumps {@code version} (the entity's {@code @Version}), so an entity loaded before the change can
 * no longer be saved over it.
 *
 * <p>{@code flushAutomatically} writes pending entity changes (e.g. the new {@code seat_holds} row these seats point
 * to) before the SQL runs; {@code clearAutomatically} drops entities cached in the persistence context, so later reads
 * in the same transaction see the updated rows.
 */
public interface ShowSeatRepository extends JpaRepository<ShowSeat, UUID> {

    boolean existsByShowId(UUID showId);

    List<ShowSeat> findByShowId(UUID showId);

    List<ShowSeat> findByShowIdAndSeatIdIn(UUID showId, Collection<String> seatIds);

    List<ShowSeat> findByHoldId(UUID holdId);

    /**
     * Marks the given seats HELD by {@code holdId}, but only those that are free: AVAILABLE, or HELD by a hold whose
     * time is already up (its Redis lock has expired too, and the sweeper just hasn't reached it yet).
     *
     * @return how many seats were taken; fewer than requested means some seat is not free and the caller rolls back
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE show_seats
               SET status = 'HELD', hold_id = :holdId, held_by = :userId, hold_expires_at = :expiresAt,
                   version = version + 1
             WHERE show_id = :showId
               AND seat_id IN (:seatIds)
               AND (status = 'AVAILABLE' OR (status = 'HELD' AND hold_expires_at <= :now))
            """)
    int holdSeats(@Param("showId") UUID showId, @Param("seatIds") Collection<String> seatIds,
            @Param("holdId") UUID holdId, @Param("userId") UUID userId, @Param("expiresAt") Instant expiresAt,
            @Param("now") Instant now);

    /**
     * Frees the seats still held by {@code holdId}. Seats that a newer hold has already taken over carry that hold's
     * id, so they are left alone.
     *
     * @return how many seats were freed
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
            UPDATE show_seats
               SET status = 'AVAILABLE', hold_id = NULL, held_by = NULL, hold_expires_at = NULL,
                   version = version + 1
             WHERE hold_id = :holdId
               AND status = 'HELD'
            """)
    int releaseSeats(@Param("holdId") UUID holdId);
}
