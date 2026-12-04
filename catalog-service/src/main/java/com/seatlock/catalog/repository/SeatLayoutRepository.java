package com.seatlock.catalog.repository;

import com.seatlock.catalog.domain.SeatLayout;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SeatLayoutRepository extends JpaRepository<SeatLayout, UUID> {

    Optional<SeatLayout> findByScreenId(UUID screenId);
}
