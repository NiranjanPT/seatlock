-- Theatres own screens; each screen has at most one seat layout made of seats.
CREATE TABLE theatres (
    id         UUID         PRIMARY KEY,
    name       VARCHAR(120) NOT NULL,
    city       VARCHAR(80)  NOT NULL,
    address    VARCHAR(300) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    updated_at TIMESTAMPTZ  NOT NULL,
    version    BIGINT       NOT NULL DEFAULT 0
);
-- City filters are case-insensitive, so the index is on lower(city)
CREATE INDEX ix_theatres_city ON theatres (lower(city));

CREATE TABLE screens (
    id         UUID        PRIMARY KEY,
    -- RESTRICT: a theatre with screens cannot be deleted (the API answers 409)
    theatre_id UUID        NOT NULL REFERENCES theatres (id) ON DELETE RESTRICT,
    name       VARCHAR(60) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    version    BIGINT      NOT NULL DEFAULT 0
);
-- Screen names are unique per theatre, ignoring case ("Audi 1" and "AUDI 1" are the same screen)
CREATE UNIQUE INDEX ux_screens_theatre_name ON screens (theatre_id, lower(name));

CREATE TABLE seat_layouts (
    id        UUID     PRIMARY KEY,
    -- One layout per screen. Deleting a screen deletes its layout.
    screen_id UUID     NOT NULL UNIQUE REFERENCES screens (id) ON DELETE CASCADE,
    row_count INTEGER  NOT NULL CHECK (row_count BETWEEN 1 AND 26),
    col_count INTEGER  NOT NULL CHECK (col_count BETWEEN 1 AND 50)
);

-- A seat's public id is its label (row_label || seat_number, e.g. "A7"), unique within a layout, so it is the key.
-- grid_row/grid_col are the 1-based drawing position; seat_number skips aisles and gaps.
-- Seats have no life of their own (they belong to exactly one layout), hence no surrogate id.
CREATE TABLE seats (
    layout_id   UUID        NOT NULL REFERENCES seat_layouts (id) ON DELETE CASCADE,
    row_label   VARCHAR(2)  NOT NULL,
    seat_number INTEGER     NOT NULL CHECK (seat_number > 0),
    grid_row    INTEGER     NOT NULL,
    grid_col    INTEGER     NOT NULL,
    category    VARCHAR(20) NOT NULL CHECK (category IN ('SILVER', 'GOLD', 'RECLINER')),
    PRIMARY KEY (layout_id, row_label, seat_number),
    CONSTRAINT ux_seats_layout_cell UNIQUE (layout_id, grid_row, grid_col)
);
