package com.seatlock.booking.service;

import com.seatlock.common.catalog.ShowSeatingInfo;
import java.sql.Timestamp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Keeps {@code show_snapshots} (movie title + start time per show) in step with catalog, for analytics: occupancy is
 * filtered by show start time, including shows that have seat activity but no booking yet.
 *
 * <p>Called wherever booking has just got a show's {@link ShowSeatingInfo} from {@code CatalogClient} (seat map, hold,
 * checkout), so there is no extra catalog call. The upsert writes only when something changed ({@code WHERE ... IS
 * DISTINCT FROM}): the usual case, an unchanged show, costs one index lookup and no new row version. A rescheduled
 * show is corrected the next time anyone opens its seat map (after {@code CatalogClient}'s cache entry expires).
 *
 * <p>Best effort: analytics must never break a seat map or a checkout, so a database error is logged and swallowed.
 */
@Component
public class ShowSnapshotRecorder {

    private static final Logger log = LoggerFactory.getLogger(ShowSnapshotRecorder.class);

    private static final String UPSERT = """
            INSERT INTO show_snapshots (show_id, movie_title, start_time) VALUES (:showId, :title, :start)
            ON CONFLICT (show_id) DO UPDATE
               SET movie_title = EXCLUDED.movie_title, start_time = EXCLUDED.start_time, updated_at = now()
             WHERE show_snapshots.movie_title IS DISTINCT FROM EXCLUDED.movie_title
                OR show_snapshots.start_time IS DISTINCT FROM EXCLUDED.start_time
            """;

    private final JdbcClient jdbc;

    public ShowSnapshotRecorder(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void record(ShowSeatingInfo seating) {
        try {
            jdbc.sql(UPSERT)
                    .param("showId", seating.showId())
                    .param("title", seating.movieTitle())
                    .param("start", Timestamp.from(seating.startTime()))
                    .update();
        } catch (DataAccessException e) {
            log.warn("Could not record the snapshot of show {}: {}", seating.showId(), e.getMessage());
        }
    }
}
