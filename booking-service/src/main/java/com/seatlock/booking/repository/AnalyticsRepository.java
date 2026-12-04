package com.seatlock.booking.repository;

import com.seatlock.booking.api.dto.MovieRevenue;
import com.seatlock.booking.api.dto.ShowOccupancy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Admin analytics as SQL aggregates, computed by PostgreSQL over the bookings' snapshot columns and the seat states.
 * Only CONFIRMED bookings count as revenue: cancelled ones were refunded and failed ones never paid.
 *
 * <p>Fine at this scale (indexes on {@code confirmed_at} and {@code show_id}); at real volume these would be read from
 * a pre-aggregated table or a separate analytics store fed by the same Kafka events.
 */
@Repository
public class AnalyticsRepository {

    /** One day's figures as the database returns them. */
    public record DayRow(LocalDate date, long bookings, long seats, BigDecimal revenue) {
    }

    private final JdbcClient jdbc;

    public AnalyticsRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Confirmed bookings per calendar day in {@code zone}, for days with at least one booking. */
    public List<DayRow> revenueByDay(Instant from, Instant to, ZoneId zone) {
        return jdbc.sql("""
                SELECT (confirmed_at AT TIME ZONE :zone)::date AS day,
                       count(*)                                AS bookings,
                       sum(cardinality(seat_ids))              AS seats,
                       sum(amount)                             AS revenue
                  FROM bookings
                 WHERE status = 'CONFIRMED' AND confirmed_at >= :from AND confirmed_at < :to
                 GROUP BY day
                 ORDER BY day
                """)
                .param("zone", zone.getId())
                .param("from", IdempotencyKeyRepository.utc(from))
                .param("to", IdempotencyKeyRepository.utc(to))
                .query((rs, n) -> new DayRow(rs.getObject("day", LocalDate.class), rs.getLong("bookings"),
                        rs.getLong("seats"), rs.getBigDecimal("revenue")))
                .list();
    }

    /** Confirmed bookings per movie, highest revenue first. */
    public List<MovieRevenue> revenueByMovie(Instant from, Instant to) {
        return jdbc.sql("""
                SELECT movie_id, movie_title,
                       count(*)                   AS bookings,
                       sum(cardinality(seat_ids)) AS seats,
                       sum(amount)                AS revenue
                  FROM bookings
                 WHERE status = 'CONFIRMED' AND confirmed_at >= :from AND confirmed_at < :to
                 GROUP BY movie_id, movie_title
                 ORDER BY revenue DESC, movie_title
                """)
                .param("from", IdempotencyKeyRepository.utc(from))
                .param("to", IdempotencyKeyRepository.utc(to))
                .query((rs, n) -> new MovieRevenue(rs.getObject("movie_id", UUID.class), rs.getString("movie_title"),
                        rs.getLong("bookings"), rs.getLong("seats"), rs.getBigDecimal("revenue")))
                .list();
    }

    /**
     * Seat states per show, from {@code show_seats}. Covers shows whose seats booking-service has initialised (on the
     * first seat map or hold); a show nobody has looked at yet has no rows and is not listed.
     *
     * @param showId one show, or null for all, most recent start time first
     */
    public List<ShowOccupancy> occupancy(UUID showId, int limit) {
        return jdbc.sql("""
                SELECT s.show_id,
                       count(*)                                     AS total,
                       count(*) FILTER (WHERE s.status = 'BOOKED')  AS booked,
                       count(*) FILTER (WHERE s.status = 'HELD')    AS held,
                       (SELECT b.movie_title FROM bookings b WHERE b.show_id = s.show_id LIMIT 1)     AS movie_title,
                       (SELECT b.show_start_time FROM bookings b WHERE b.show_id = s.show_id LIMIT 1) AS start_time
                  FROM show_seats s
                 WHERE CAST(:showId AS uuid) IS NULL OR s.show_id = :showId
                 GROUP BY s.show_id
                 ORDER BY start_time DESC NULLS LAST, s.show_id
                 LIMIT :limit
                """)
                .param("showId", showId)
                .param("limit", limit)
                .query((rs, n) -> {
                    long total = rs.getLong("total");
                    long booked = rs.getLong("booked");
                    OffsetDateTime start = rs.getObject("start_time", OffsetDateTime.class);
                    return new ShowOccupancy(rs.getObject("show_id", UUID.class), rs.getString("movie_title"),
                            start == null ? null : start.toInstant(), total, booked, rs.getLong("held"),
                            percent(booked, total));
                })
                .list();
    }

    private static BigDecimal percent(long part, long whole) {
        if (whole == 0) {
            return BigDecimal.ZERO.setScale(1);
        }
        return BigDecimal.valueOf(part * 100L).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }
}
