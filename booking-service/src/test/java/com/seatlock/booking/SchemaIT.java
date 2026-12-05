package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.RefundStatus;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.ShowSnapshot;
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
    void aShowHasOneSnapshotWithATitleAndStartTime() {
        UUID showId = UUID.randomUUID();
        jdbc.sql("INSERT INTO show_snapshots (show_id, movie_title, start_time) VALUES (?, 'Orbit', now())")
                .param(showId).update();

        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO show_snapshots (show_id, movie_title, start_time) VALUES (?, 'Orbit', now())")
                .param(showId).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("show_snapshots_pkey");
        assertThatThrownBy(() -> jdbc.sql(
                "INSERT INTO show_snapshots (show_id, movie_title, start_time) VALUES (?, NULL, now())")
                .param(UUID.randomUUID()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aBookingIsUniquePerHold() {
        SeatHold hold = newHold(UUID.randomUUID(), UUID.randomUUID());

        Booking booking = bookings.save(newBooking(hold));
        assertThat(bookings.findByHoldId(hold.getId())).get()
                .extracting(Booking::getId, Booking::getStatus, Booking::getRefundStatus)
                .containsExactly(booking.getId(), BookingStatus.PENDING_PAYMENT, RefundStatus.NONE);

        assertThatThrownBy(() -> bookings.saveAndFlush(newBooking(hold)))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_bookings_hold");
    }

    @Test
    void aConfirmedBookingMustHaveATicketAndAFailedOneAReason() {
        Booking booking = bookings.save(newBooking(newHold(UUID.randomUUID(), UUID.randomUUID())));

        assertThatThrownBy(() -> jdbc.sql("UPDATE bookings SET status = 'CONFIRMED' WHERE id = ?")
                .param(booking.getId()).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_bookings_ticket_when_confirmed");
        assertThatThrownBy(() -> jdbc.sql("UPDATE bookings SET status = 'FAILED' WHERE id = ?")
                .param(booking.getId()).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ck_bookings_reason_when_failed");
    }

    @Test
    void ticketCodesAreUnique() {
        Booking first = bookings.save(newBooking(newHold(UUID.randomUUID(), UUID.randomUUID())));
        Booking second = bookings.save(newBooking(newHold(UUID.randomUUID(), UUID.randomUUID())));
        String sql = "UPDATE bookings SET status = 'CONFIRMED', ticket_code = 'AAAA-BBBB-CCCC-DDDD',"
                + " confirmed_at = now() WHERE id = ?";
        jdbc.sql(sql).param(first.getId()).update();

        assertThatThrownBy(() -> jdbc.sql(sql).param(second.getId()).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("ux_bookings_ticket_code");
    }

    private static Booking newBooking(SeatHold hold) {
        return new Booking(hold, "someone@example.com", "Someone", new ShowSnapshot(UUID.randomUUID(), "Orbit",
                "Garden City Cinemas", "Screen 1", "Bengaluru", Instant.now().plus(2, ChronoUnit.DAYS)));
    }
}
