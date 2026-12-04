package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.repository.BookingRepository;
import com.seatlock.booking.repository.SeatHoldRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The database constraints that back the service's own checks: they hold even for a write that skips the service
 * (a bug, a manual fix in psql, a future code path).
 */
class SchemaIT extends AbstractIntegrationTest {

    @Autowired
    SeatHoldRepository holds;

    @Autowired
    BookingRepository bookings;

    @Autowired
    JdbcClient jdbc;

    private SeatHold newHold(UUID userId, UUID showId) {
        return holds.save(new SeatHold(UUID.randomUUID(), userId, showId, List.of("A1"), new BigDecimal("150.00"),
                Instant.now().plus(5, ChronoUnit.MINUTES)));
    }

    @Test
    void aHoldIsStoredWithItsSeatsAndAVersion() {
        SeatHold saved = newHold(UUID.randomUUID(), UUID.randomUUID());

        SeatHold loaded = holds.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getSeatIds()).containsExactly("A1");
        assertThat(loaded.isActive()).isTrue();
        assertThat(loaded.getVersion()).isZero();
    }

    @Test
    void aUserCannotHaveTwoActiveHoldsForTheSameShow() {
        UUID userId = UUID.randomUUID();
        UUID showId = UUID.randomUUID();
        newHold(userId, showId);

        assertThatThrownBy(() -> newHold(userId, showId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_seat_holds_one_active_per_user_show");
        // ...but another show is fine
        newHold(userId, UUID.randomUUID());
    }

    @Test
    void aHeldSeatMustNameItsHold() {
        UUID showId = UUID.randomUUID();
        jdbc.sql("INSERT INTO show_seats (show_id, seat_id, category) VALUES (?, 'A1', 'SILVER')")
                .param(showId).update();

        assertThatThrownBy(() -> jdbc.sql("UPDATE show_seats SET status = 'HELD' WHERE show_id = ?")
                .param(showId).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_show_seats_held_has_hold");
    }

    @Test
    void aBookingIsUniquePerHold() {
        SeatHold hold = newHold(UUID.randomUUID(), UUID.randomUUID());

        Booking booking = bookings.save(new Booking(hold.getUserId(), hold.getShowId(), hold.getId(),
                hold.getSeatIds(), hold.getAmount()));
        assertThat(bookings.findByHoldId(hold.getId())).get()
                .extracting(Booking::getId, Booking::getStatus)
                .containsExactly(booking.getId(), BookingStatus.PENDING);

        assertThatThrownBy(() -> bookings.saveAndFlush(new Booking(hold.getUserId(), hold.getShowId(), hold.getId(),
                hold.getSeatIds(), hold.getAmount())))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_bookings_hold");
    }
}
