package com.seatlock.booking.repository;

import com.seatlock.booking.domain.Booking;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Bookings; used by the checkout saga (P5). */
public interface BookingRepository extends JpaRepository<Booking, UUID> {

    Optional<Booking> findByHoldId(UUID holdId);
}
