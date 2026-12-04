package com.seatlock.booking.domain;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Domain event: some seats of a show changed state. Published with Spring's {@code ApplicationEventPublisher}
 * <em>inside</em> the database transaction that made the change; {@code SeatEventPublisher} only acts on it once that
 * transaction has committed, so a rolled-back change is never announced.
 *
 * @param eventId    unique per event, so a client can ignore a duplicate
 * @param seatIds    exactly the seats that changed, in layout order
 * @param holdId     the hold the change belongs to
 * @param heldUntil  for HELD: when the hold runs out; otherwise null
 * @param occurredAt when the change was made
 */
public record SeatStatusChanged(
        UUID eventId,
        UUID showId,
        List<String> seatIds,
        SeatEventType type,
        UUID holdId,
        Instant heldUntil,
        Instant occurredAt) {

    public SeatStatusChanged {
        Objects.requireNonNull(showId, "showId");
        Objects.requireNonNull(type, "type");
        seatIds = List.copyOf(seatIds);
    }

    /** A new hold took all of its seats. */
    public static SeatStatusChanged held(SeatHold hold, Instant now) {
        return new SeatStatusChanged(UUID.randomUUID(), hold.getShowId(), hold.getSeatIds(), SeatEventType.HELD,
                hold.getId(), hold.getExpiresAt(), now);
    }

    /** The user released the hold; {@code freedSeatIds} are the seats that actually became AVAILABLE. */
    public static SeatStatusChanged released(SeatHold hold, List<String> freedSeatIds, Instant now) {
        return closed(hold, freedSeatIds, SeatEventType.RELEASED, now);
    }

    /** The hold ran out; {@code freedSeatIds} are the seats that actually became AVAILABLE. */
    public static SeatStatusChanged expired(SeatHold hold, List<String> freedSeatIds, Instant now) {
        return closed(hold, freedSeatIds, SeatEventType.EXPIRED, now);
    }

    /**
     * A cancelled booking gave its seats back (BOOKED → AVAILABLE). Announced as RELEASED: for clients the seats
     * simply became free again. {@code holdId} is the hold the booking was made from.
     */
    public static SeatStatusChanged released(UUID showId, List<String> freedSeatIds, UUID holdId, Instant now) {
        return new SeatStatusChanged(UUID.randomUUID(), showId, freedSeatIds, SeatEventType.RELEASED, holdId, null,
                now);
    }

    /** Checkout converted a hold into a booking. Published by checkout's confirm transaction. */
    public static SeatStatusChanged booked(UUID showId, List<String> seatIds, UUID holdId, Instant now) {
        return new SeatStatusChanged(UUID.randomUUID(), showId, seatIds, SeatEventType.BOOKED, holdId, null, now);
    }

    private static SeatStatusChanged closed(SeatHold hold, List<String> freedSeatIds, SeatEventType type,
            Instant now) {
        return new SeatStatusChanged(UUID.randomUUID(), hold.getShowId(), freedSeatIds, type, hold.getId(), null, now);
    }
}
