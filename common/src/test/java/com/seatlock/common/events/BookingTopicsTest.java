package com.seatlock.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BookingTopicsTest {

    @Test
    void everyTypeHasItsOwnTopic() {
        assertThat(BookingTopics.forType(BookingEventType.CONFIRMED)).isEqualTo("booking.confirmed");
        assertThat(BookingTopics.forType(BookingEventType.CANCELLED)).isEqualTo("booking.cancelled");
        assertThat(BookingTopics.forType(BookingEventType.FAILED)).isEqualTo("booking.failed");
        assertThat(BookingTopics.ALL).containsExactly("booking.confirmed", "booking.cancelled", "booking.failed");
    }

    @Test
    void deadLetterTopicAppendsDltSuffix() {
        assertThat(BookingTopics.deadLetter(BookingTopics.CONFIRMED)).isEqualTo("booking.confirmed.DLT");
    }

    @Test
    void eventKnowsItsTopicAndCopiesSeatIds() {
        List<String> seats = new ArrayList<>(List.of("A1", "A2"));
        BookingEvent event = new BookingEvent(UUID.randomUUID(), BookingEventType.FAILED, UUID.randomUUID(),
                UUID.randomUUID(), "a@example.com", "A", UUID.randomUUID(), Instant.now(), UUID.randomUUID(),
                "Orbit", "Garden City", "Screen 1", "Bengaluru", seats, new BigDecimal("300.00"),
                BookingEvent.CURRENCY_INR, null, "PAYMENT_DECLINED", Instant.now());
        seats.add("A3");

        assertThat(event.topic()).isEqualTo(BookingTopics.FAILED);
        assertThat(event.seatIds()).containsExactly("A1", "A2");
        assertThatThrownBy(() -> event.seatIds().add("B1")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void toStringLeavesOutPersonalData() {
        BookingEvent event = new BookingEvent(UUID.randomUUID(), BookingEventType.CONFIRMED, UUID.randomUUID(),
                UUID.randomUUID(), "asha@example.com", "Asha Rao", UUID.randomUUID(), Instant.now(),
                UUID.randomUUID(), "Orbit", "Garden City", "Screen 1", "Bengaluru", List.of("A1"),
                new BigDecimal("150.00"), BookingEvent.CURRENCY_INR, "CODE", null, Instant.now());

        assertThat(event.toString()).contains(event.eventId().toString(), event.bookingId().toString())
                .doesNotContain("asha@example.com", "Asha Rao");
    }
}
