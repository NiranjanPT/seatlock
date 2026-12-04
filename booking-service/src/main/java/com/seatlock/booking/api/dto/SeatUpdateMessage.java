package com.seatlock.booking.api.dto;

import com.seatlock.booking.domain.SeatEventType;
import com.seatlock.booking.domain.SeatStatusChanged;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A live seat update: the JSON body sent to STOMP subscribers of {@code /topic/shows/{showId}/seats}, and the message
 * on the Redis channel {@code seat-events} between replicas.
 *
 * <p>Deliberately <b>no personal data</b> (no user id, email or name): any signed-in user may watch any show. The
 * holdId lets the browser that made a hold recognise its own seats; it grants nothing, because reading or releasing
 * a hold needs the owner's token.
 *
 * @param eventId    unique per update; clients can drop duplicates
 * @param seatIds    the seats that changed, in layout order
 * @param status     HELD, RELEASED, EXPIRED or BOOKED (RELEASED and EXPIRED both mean "AVAILABLE again")
 * @param holdId     the hold the change belongs to
 * @param heldUntil  for HELD: when the seats are released unless booked; otherwise null
 * @param occurredAt when the change was made
 */
public record SeatUpdateMessage(
        UUID eventId,
        UUID showId,
        List<String> seatIds,
        SeatEventType status,
        UUID holdId,
        Instant heldUntil,
        Instant occurredAt) {

    public static SeatUpdateMessage from(SeatStatusChanged event) {
        return new SeatUpdateMessage(event.eventId(), event.showId(), event.seatIds(), event.type(), event.holdId(),
                event.heldUntil(), event.occurredAt());
    }

    /** The STOMP topic this update goes to. */
    public String destination() {
        return "/topic/shows/" + showId + "/seats";
    }
}
