package com.seatlock.booking.service;

import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.catalog.ShowSeatingInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a show's {@code show_seats} rows from catalog-service's layout the first time the show is used (lazily, so
 * catalog never has to notify booking about new shows).
 *
 * <p>Safe when many requests do it at once: {@code ON CONFLICT DO NOTHING} turns a duplicate insert into a no-op, and
 * every caller inserts in the same (layout) order, so concurrent inserts wait for each other instead of deadlocking.
 * A show's seats never change once it exists (catalog locks the layout), so "any rows exist" means "all rows exist".
 */
@Component
public class ShowSeatInitializer {

    private static final String INSERT_SEAT = """
            INSERT INTO show_seats (show_id, seat_id, category) VALUES (?, ?, ?)
            ON CONFLICT (show_id, seat_id) DO NOTHING
            """;

    private final ShowSeatRepository showSeats;
    private final JdbcTemplate jdbc;

    public ShowSeatInitializer(ShowSeatRepository showSeats, JdbcTemplate jdbc) {
        this.showSeats = showSeats;
        this.jdbc = jdbc;
    }

    @Transactional
    public void ensureSeats(ShowSeatingInfo seating) {
        if (showSeats.existsByShowId(seating.showId())) {
            return;
        }
        // One JDBC batch: a single round trip for the whole layout (up to 26 x 50 seats)
        jdbc.batchUpdate(INSERT_SEAT, seating.seats(), seating.seats().size(), (statement, seat) -> {
            statement.setObject(1, seating.showId());
            statement.setString(2, seat.seatId());
            statement.setString(3, seat.category().name());
        });
    }
}
