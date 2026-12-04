package com.seatlock.notification.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingEventType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BookingEventValidatorTest {

    private final BookingEventValidator validator = new BookingEventValidator();

    private static BookingEvent event(BookingEventType type, String email, String ticketCode) {
        return new BookingEvent(UUID.randomUUID(), type, UUID.randomUUID(), UUID.randomUUID(), email, "Asha",
                UUID.randomUUID(), Instant.now(), UUID.randomUUID(), "Orbit", "Garden City", "Screen 1", "Bengaluru",
                List.of("A1"), new BigDecimal("150.00"), "INR", ticketCode, null, Instant.now());
    }

    @Test
    void aCompleteEventOnItsOwnTopicIsValid() {
        assertThatCode(() -> validator.validate(event(BookingEventType.CONFIRMED, "a@example.com", "CODE"),
                "booking.confirmed")).doesNotThrowAnyException();
        assertThatCode(() -> validator.validate(event(BookingEventType.FAILED, "a@example.com", null),
                "booking.failed")).doesNotThrowAnyException();
    }

    @Test
    void problemsAreNamedButValuesAreNotRepeated() {
        BookingEvent event = event(BookingEventType.CONFIRMED, "not-an-address", null);

        assertThatThrownBy(() -> validator.validate(event, "booking.cancelled"))
                .isInstanceOf(InvalidEventException.class)
                .hasMessageContaining("email")
                .hasMessageContaining("ticketCode")
                .hasMessageContaining("does not match topic booking.cancelled")
                .hasMessageNotContaining("not-an-address");
    }

    @Test
    void aNullRecordIsInvalid() {
        assertThatThrownBy(() -> validator.validate(null, "booking.confirmed"))
                .isInstanceOf(InvalidEventException.class);
    }
}
