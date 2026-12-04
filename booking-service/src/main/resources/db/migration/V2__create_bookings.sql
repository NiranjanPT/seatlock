-- Bookings: created by checkout (P5) from a hold. The table exists from P3 so the schema is complete.
CREATE TABLE bookings (
    id                uuid          PRIMARY KEY,
    user_id           uuid          NOT NULL,
    show_id           uuid          NOT NULL,
    -- At most one booking per hold: a retried checkout finds the existing booking instead of charging twice
    hold_id           uuid          NOT NULL REFERENCES seat_holds (id),
    seat_ids          varchar(8)[]  NOT NULL CHECK (cardinality(seat_ids) > 0),
    amount            numeric(10,2) NOT NULL CHECK (amount >= 0),
    status            varchar(20)   NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'FAILED', 'CANCELLED')),
    payment_reference varchar(100),
    created_at        timestamptz   NOT NULL,
    updated_at        timestamptz   NOT NULL,
    version           bigint        NOT NULL DEFAULT 0,
    CONSTRAINT ux_bookings_hold UNIQUE (hold_id)
);

-- "My bookings", newest first
CREATE INDEX ix_bookings_user_created ON bookings (user_id, created_at DESC);
-- Per-show analytics (P5)
CREATE INDEX ix_bookings_show ON bookings (show_id);
