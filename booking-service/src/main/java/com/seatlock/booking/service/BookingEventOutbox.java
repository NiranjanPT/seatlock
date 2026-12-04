package com.seatlock.booking.service;

import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.web.CorrelationIds;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes a {@link BookingEvent} into the transactional outbox, in the caller's transaction (the one that changes the
 * booking). {@code OutboxRelay} publishes it to Kafka after the commit.
 *
 * <p>The correlation id of the request (or job run) that caused the change is stored with the event and becomes the
 * Kafka header {@code X-Correlation-Id}, so a confirmation email can be traced back to the checkout request.
 */
@Component
public class BookingEventOutbox {

    private final OutboxRepository outbox;
    private final JsonMapper jsonMapper;

    public BookingEventOutbox(OutboxRepository outbox, JsonMapper jsonMapper) {
        this.outbox = outbox;
        this.jsonMapper = jsonMapper;
    }

    /** Records that {@code booking} reached the state {@code type} announces. Needs the caller's transaction. */
    public BookingEvent record(Booking booking, BookingEventType type, Instant now) {
        BookingEvent event = toEvent(booking, type, now);
        String correlationId = MDC.get(CorrelationIds.MDC_KEY);
        outbox.add(event.eventId(), booking.getId(), event.topic(), type.name(), jsonMapper.writeValueAsString(event),
                correlationId != null ? correlationId : CorrelationIds.newId(), now);
        return event;
    }

    static BookingEvent toEvent(Booking booking, BookingEventType type, Instant now) {
        return new BookingEvent(
                UUID.randomUUID(),
                type,
                booking.getId(),
                booking.getUserId(),
                booking.getUserEmail(),
                booking.getUserName(),
                booking.getShowId(),
                booking.getShowStartTime(),
                booking.getMovieId(),
                booking.getMovieTitle(),
                booking.getTheatreName(),
                booking.getScreenName(),
                booking.getCity(),
                booking.getSeatIds(),
                booking.getAmount(),
                BookingEvent.CURRENCY_INR,
                booking.getTicketCode(),
                booking.getFailureReason() == null ? null : booking.getFailureReason().name(),
                now);
    }
}
