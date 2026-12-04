package com.seatlock.common.events;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A booking state change, published by booking-service (via its transactional outbox) to
 * {@code booking.confirmed}, {@code booking.cancelled} or {@code booking.failed} and consumed by notification-service.
 *
 * <p>It carries everything an email needs, so consumers never call back into booking, catalog or auth: the user's
 * {@code email} and {@code name} come from the JWT at checkout (CLAUDE.md decision 5) and the show details from
 * catalog's seating info, both snapshotted on the booking row.
 *
 * <p>Delivery is <b>at-least-once</b>: the same event (same {@code eventId}) can arrive more than once, so consumers
 * must deduplicate by {@code eventId}.
 *
 * <p>{@code email} and {@code name} are personal data: log {@code eventId}/{@code bookingId}, never these.
 *
 * @param eventId       unique per event; the consumer's deduplication key (also the outbox row id)
 * @param ticketCode    the ticket code for the QR; set for CONFIRMED and CANCELLED, null for FAILED
 * @param failureReason why checkout failed (e.g. {@code PAYMENT_DECLINED}); null unless FAILED
 * @param amount        total price, scale 2, in {@code currency}
 */
public record BookingEvent(
        UUID eventId,
        BookingEventType type,
        UUID bookingId,
        UUID userId,
        String email,
        String name,
        UUID showId,
        Instant showStartTime,
        UUID movieId,
        String movieTitle,
        String theatreName,
        String screenName,
        String city,
        List<String> seatIds,
        BigDecimal amount,
        String currency,
        String ticketCode,
        String failureReason,
        Instant occurredAt) {

    /** Prices are in Indian rupees throughout SeatLock. */
    public static final String CURRENCY_INR = "INR";

    public BookingEvent {
        seatIds = seatIds == null ? null : List.copyOf(seatIds);
    }

    /**
     * Without {@code email} and {@code name}: frameworks log records on failure (Spring Kafka logs the failed
     * {@code ConsumerRecord}, value included), and personal data must not reach the logs that way.
     */
    @Override
    public String toString() {
        return "BookingEvent[eventId=" + eventId + ", type=" + type + ", bookingId=" + bookingId + ", userId=" + userId
                + ", showId=" + showId + ", seatIds=" + seatIds + ", amount=" + amount + ", occurredAt=" + occurredAt
                + "]";
    }

    /** Topic this event belongs on. */
    public String topic() {
        return BookingTopics.forType(type);
    }
}
