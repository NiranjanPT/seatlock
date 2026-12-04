package com.seatlock.notification.service;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.events.BookingTopics;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Checks that an event has what its email needs, and that it arrived on its type's topic. Hand-written rather than
 * Bean Validation: the record lives in {@code common}, which stays free of framework annotations.
 */
@Component
public class BookingEventValidator {

    /** Deliberately loose: the address came from a registered account; this only rejects obvious garbage. */
    private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+");

    /** @throws InvalidEventException naming every problem (field names only) */
    public void validate(BookingEvent event, String topic) {
        List<String> problems = new ArrayList<>();
        if (event == null) {
            throw new InvalidEventException(List.of("empty record"));
        }
        require(event.eventId() != null, "eventId", problems);
        require(event.type() != null, "type", problems);
        require(event.bookingId() != null, "bookingId", problems);
        require(event.email() != null && EMAIL.matcher(event.email()).matches(), "email", problems);
        require(event.name() != null && !event.name().isBlank(), "name", problems);
        require(event.movieTitle() != null && !event.movieTitle().isBlank(), "movieTitle", problems);
        require(event.showStartTime() != null, "showStartTime", problems);
        require(event.seatIds() != null && !event.seatIds().isEmpty(), "seatIds", problems);
        require(event.amount() != null, "amount", problems);
        if (event.type() != null) {
            require(BookingTopics.forType(event.type()).equals(topic), "type does not match topic " + topic,
                    problems);
            if (event.type() != BookingEventType.FAILED) {
                require(event.ticketCode() != null, "ticketCode", problems);
            }
        }
        if (!problems.isEmpty()) {
            throw new InvalidEventException(problems);
        }
    }

    private static void require(boolean ok, String problem, List<String> problems) {
        if (!ok) {
            problems.add(problem);
        }
    }
}
