package com.seatlock.common.events;

import java.util.List;

/**
 * Kafka topic names for booking events, shared by the producer (booking-service) and the consumer
 * (notification-service) so they cannot drift apart. The broker has auto-create switched off, so services declare
 * these as {@code NewTopic} beans.
 *
 * <p>Every topic has {@link #PARTITIONS} partitions and is keyed by booking id, so all events of one booking land on
 * the same partition. A dead-letter topic ({@code <topic>.DLT}) has the same partition count, because Spring's
 * {@code DeadLetterPublishingRecoverer} writes a failed record to the same partition number it came from.
 */
public final class BookingTopics {

    public static final String CONFIRMED = "booking.confirmed";
    public static final String CANCELLED = "booking.cancelled";
    public static final String FAILED = "booking.failed";

    public static final String DLT_SUFFIX = ".DLT";

    public static final int PARTITIONS = 3;

    /** All main topics, in a stable order. */
    public static final List<String> ALL = List.of(CONFIRMED, CANCELLED, FAILED);

    private BookingTopics() {
    }

    public static String forType(BookingEventType type) {
        return switch (type) {
            case CONFIRMED -> CONFIRMED;
            case CANCELLED -> CANCELLED;
            case FAILED -> FAILED;
        };
    }

    public static String deadLetter(String topic) {
        return topic + DLT_SUFFIX;
    }
}
