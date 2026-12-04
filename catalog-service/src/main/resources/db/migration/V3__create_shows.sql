-- btree_gist lets an EXCLUDE constraint mix "=" on a uuid with "&&" (overlap) on a range.
-- It is a trusted extension (PostgreSQL 13+), so the database owner may create it without superuser rights.
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE shows (
    id         UUID        PRIMARY KEY,
    -- RESTRICT: a movie or screen that has shows cannot be deleted (the API answers 409)
    movie_id   UUID        NOT NULL REFERENCES movies (id) ON DELETE RESTRICT,
    screen_id  UUID        NOT NULL REFERENCES screens (id) ON DELETE RESTRICT,
    start_time TIMESTAMPTZ NOT NULL,
    end_time   TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version    BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT ck_shows_time_order CHECK (end_time > start_time),
    -- The last line of defence against double-scheduling a screen: two shows on the same screen may not have
    -- overlapping [start, end) ranges. The service checks first (nice error message); this catches the race where
    -- two admins pass that check at the same moment.
    CONSTRAINT ex_shows_screen_overlap EXCLUDE USING gist (
        screen_id WITH =,
        tstzrange(start_time, end_time, '[)') WITH &&
    )
);
CREATE INDEX ix_shows_movie_start ON shows (movie_id, start_time);

-- CategoryPrice: one price per seat category per show (INR, two decimals; never floating point for money)
CREATE TABLE show_prices (
    show_id  UUID          NOT NULL REFERENCES shows (id) ON DELETE CASCADE,
    category VARCHAR(20)   NOT NULL CHECK (category IN ('SILVER', 'GOLD', 'RECLINER')),
    price    NUMERIC(10, 2) NOT NULL CHECK (price >= 0),
    PRIMARY KEY (show_id, category)
);
