-- What booking knows about a show from catalog: its movie title and start time (P11 analytics).
--
-- Bookings already copy these at checkout (V3), but a show whose seat map was opened or held without any booking had
-- no title or start time in bookingdb, so occupancy could not be filtered by date. This table is upserted every time
-- booking gets the show's seating info from catalog (seat map, hold, checkout), so it is complete for every show with
-- seat activity and heals itself after a reschedule the next time anyone opens the seat map. Bookings keep their own
-- snapshot: a ticket shows what was sold.
CREATE TABLE show_snapshots (
    show_id     uuid         PRIMARY KEY,
    movie_title varchar(200) NOT NULL,
    start_time  timestamptz  NOT NULL,
    created_at  timestamptz  NOT NULL DEFAULT now(),
    updated_at  timestamptz  NOT NULL DEFAULT now()
);

-- Occupancy for a date range reads shows by start time.
CREATE INDEX ix_show_snapshots_start_time ON show_snapshots (start_time);
