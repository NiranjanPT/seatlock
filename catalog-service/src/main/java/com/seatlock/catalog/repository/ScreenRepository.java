package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.Screen;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScreenRepository extends JpaRepository<Screen, UUID> {

    List<Screen> findByTheatreIdOrderByNameAsc(UUID theatreId);

    Optional<Screen> findByIdAndTheatreId(UUID id, UUID theatreId);

    boolean existsByTheatreId(UUID theatreId);

    boolean existsByTheatreIdAndNameIgnoreCase(UUID theatreId, String name);

    /**
     * {@code SELECT ... FOR UPDATE} on the screen row. Replacing a layout and scheduling a show on the same screen
     * both take this lock first, so they run one after the other: a show can never be created against a layout that
     * is being swapped out underneath it. The wait is bounded by PostgreSQL's {@code lock_timeout} (set on every
     * pooled connection, application.yml); past it the call fails with a {@code PessimisticLockingFailureException}.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Screen s join fetch s.theatre where s.id = :id")
    Optional<Screen> findByIdForUpdate(@Param("id") UUID id);
}
