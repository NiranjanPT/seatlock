package com.seatlock.booking.service;

import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.repository.BookingRepository;
import com.seatlock.common.security.Role;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/** Reading bookings: a user's own history, and single bookings for their owner or an admin. */
@Service
public class BookingService {

    private final BookingRepository bookings;

    public BookingService(BookingRepository bookings) {
        this.bookings = bookings;
    }

    /**
     * @throws ResourceNotFoundException no such booking (404)
     * @throws NotBookingOwnerException  someone else's booking and the caller is not an ADMIN (403)
     */
    public Booking get(AuthenticatedUser user, UUID bookingId) {
        Booking booking = bookings.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking " + bookingId + " does not exist"));
        if (!booking.isOwnedBy(user.id()) && user.role() != Role.ADMIN) {
            throw new NotBookingOwnerException(bookingId);
        }
        return booking;
    }

    /** The user's bookings, newest first. */
    public Page<Booking> mine(UUID userId, int page, int size) {
        return bookings.findByUserIdOrderByCreatedAtDesc(userId, PageRequest.of(page, size));
    }
}
