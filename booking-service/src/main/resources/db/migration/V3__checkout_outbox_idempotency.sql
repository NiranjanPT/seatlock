-- P5: checkout saga, transactional outbox and idempotency keys.

-- ---------------------------------------------------------------------------------------------------- bookings
-- PENDING becomes PENDING_PAYMENT: the only thing a pending booking waits for is the payment step of the saga.
ALTER TABLE bookings DROP CONSTRAINT bookings_status_check;
UPDATE bookings SET status = 'PENDING_PAYMENT' WHERE status = 'PENDING';
ALTER TABLE bookings
    ADD CONSTRAINT ck_bookings_status
        CHECK (status IN ('PENDING_PAYMENT', 'CONFIRMED', 'FAILED', 'CANCELLED'));

-- Snapshot of the user and the show at checkout. Kafka events, emails, cancellation (start time) and analytics read
-- these, so nothing after checkout needs auth-service or catalog-service. The table is empty before P5 (no code
-- created bookings), so NOT NULL needs no default.
ALTER TABLE bookings
    ADD COLUMN user_email      varchar(254) NOT NULL,
    ADD COLUMN user_name       varchar(100) NOT NULL,
    ADD COLUMN movie_id        uuid         NOT NULL,
    ADD COLUMN movie_title     varchar(255) NOT NULL,
    ADD COLUMN theatre_name    varchar(255) NOT NULL,
    ADD COLUMN screen_name     varchar(100) NOT NULL,
    ADD COLUMN city            varchar(100) NOT NULL,
    ADD COLUMN show_start_time timestamptz  NOT NULL,
    -- Shown as a QR code; random (80 bits), so it cannot be guessed from another ticket
    ADD COLUMN ticket_code     varchar(19),
    ADD COLUMN failure_reason  varchar(30),
    -- A refund is owed (PENDING) from the same transaction that cancels/fails the booking until the payment provider
    -- confirms it (REFUNDED); a scheduled job retries PENDING ones, so a refund can never be forgotten.
    ADD COLUMN refund_status   varchar(10)  NOT NULL DEFAULT 'NONE',
    ADD COLUMN confirmed_at    timestamptz,
    ADD COLUMN failed_at       timestamptz,
    ADD COLUMN cancelled_at    timestamptz,
    ADD COLUMN refunded_at     timestamptz,
    ADD CONSTRAINT ux_bookings_ticket_code UNIQUE (ticket_code),
    ADD CONSTRAINT ck_bookings_failure_reason
        CHECK (failure_reason IN ('PAYMENT_DECLINED', 'PAYMENT_ERROR', 'HOLD_LOST', 'ABANDONED')),
    ADD CONSTRAINT ck_bookings_refund_status CHECK (refund_status IN ('NONE', 'PENDING', 'REFUNDED')),
    -- A confirmed (or later cancelled) booking always has its ticket; a failed one always says why
    ADD CONSTRAINT ck_bookings_ticket_when_confirmed
        CHECK (status NOT IN ('CONFIRMED', 'CANCELLED') OR (ticket_code IS NOT NULL AND confirmed_at IS NOT NULL)),
    ADD CONSTRAINT ck_bookings_reason_when_failed
        CHECK (status <> 'FAILED' OR (failure_reason IS NOT NULL AND failed_at IS NOT NULL));

-- Stale-checkout recovery: bookings stuck in PENDING_PAYMENT (the process died mid-saga)
CREATE INDEX ix_bookings_pending_payment ON bookings (created_at) WHERE status = 'PENDING_PAYMENT';
-- Refund retry: refunds owed but not yet confirmed by the payment provider
CREATE INDEX ix_bookings_refund_pending ON bookings (updated_at) WHERE refund_status = 'PENDING';
-- Revenue analytics by day / movie
CREATE INDEX ix_bookings_confirmed_at ON bookings (confirmed_at) WHERE status = 'CONFIRMED';

-- ---------------------------------------------------------------------------------------------------- outbox
-- Transactional outbox: a booking state change and the event announcing it are written in ONE local transaction,
-- so an event is never lost (state committed, publish failed) or invented (published, state rolled back).
-- OutboxRelay publishes unsent rows to Kafka afterwards (at-least-once) and stamps sent_at.
CREATE TABLE outbox_events (
    -- = BookingEvent.eventId, the consumers' deduplication key
    id             uuid         PRIMARY KEY,
    -- The booking id: the Kafka message key, so one booking's events share a partition
    aggregate_id   uuid         NOT NULL,
    topic          varchar(100) NOT NULL,
    event_type     varchar(30)  NOT NULL,
    payload        jsonb        NOT NULL,
    correlation_id varchar(100),
    created_at     timestamptz  NOT NULL,
    sent_at        timestamptz,
    attempts       integer      NOT NULL DEFAULT 0,
    last_error     varchar(500)
);

-- The relay's work list: small, because sent rows drop out of it
CREATE INDEX ix_outbox_unsent ON outbox_events (created_at, id) WHERE sent_at IS NULL;
-- Housekeeping deletes old sent rows
CREATE INDEX ix_outbox_sent ON outbox_events (sent_at) WHERE sent_at IS NOT NULL;

-- ---------------------------------------------------------------------------------------------------- idempotency
-- POST /api/v1/bookings requires an Idempotency-Key header. The first request with a key records it here, in the
-- same transaction that creates the booking; when the saga ends, the exact response is stored, and every replay of
-- the key returns that response instead of running checkout (and payment) again.
CREATE TABLE idempotency_keys (
    -- Keys are unique per user: two users may (accidentally) pick the same key without colliding
    user_id         uuid         NOT NULL,
    idempotency_key varchar(100) NOT NULL,
    -- SHA-256 of the request body: the same key with a different body is a client bug (422), not a replay
    request_hash    char(64)     NOT NULL,
    booking_id      uuid         NOT NULL REFERENCES bookings (id),
    status          varchar(12)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status integer,
    response_body   text,
    created_at      timestamptz  NOT NULL,
    completed_at    timestamptz,
    PRIMARY KEY (user_id, idempotency_key),
    CONSTRAINT ux_idempotency_keys_booking UNIQUE (booking_id),
    CONSTRAINT ck_idempotency_keys_completed
        CHECK (status <> 'COMPLETED' OR (response_status IS NOT NULL AND response_body IS NOT NULL))
);

-- Housekeeping deletes keys older than the retention period (24 h)
CREATE INDEX ix_idempotency_keys_created ON idempotency_keys (created_at);
