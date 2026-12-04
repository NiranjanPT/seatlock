package com.seatlock.notification.messaging;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingTopics;
import com.seatlock.common.web.CorrelationIds;
import com.seatlock.notification.service.BookingEventValidator;
import com.seatlock.notification.service.NotificationService;
import java.nio.charset.StandardCharsets;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes the booking topics, one listener per topic (each can be scaled, paused or given its own settings). Errors
 * propagate to the container's error handler ({@code KafkaConfig}): retry with backoff, then dead-letter topic.
 *
 * <p>{@code idIsGroup = false}: by default a listener's {@code id} would also become its consumer group, splitting the
 * service into three groups; all three share the configured {@code spring.kafka.consumer.group-id}
 * ({@code notification-service}) instead.
 *
 * <p>The record's {@code X-Correlation-Id} header (set by booking-service from the checkout request) goes into the
 * logging MDC, so this service's log lines can be matched with the request that caused them.
 */
@Component
public class BookingEventListener {

    private final BookingEventValidator validator;
    private final NotificationService notifications;

    public BookingEventListener(BookingEventValidator validator, NotificationService notifications) {
        this.validator = validator;
        this.notifications = notifications;
    }

    @KafkaListener(id = "booking-confirmed", idIsGroup = false, topics = BookingTopics.CONFIRMED)
    void onConfirmed(ConsumerRecord<String, BookingEvent> record) {
        handle(record);
    }

    @KafkaListener(id = "booking-cancelled", idIsGroup = false, topics = BookingTopics.CANCELLED)
    void onCancelled(ConsumerRecord<String, BookingEvent> record) {
        handle(record);
    }

    @KafkaListener(id = "booking-failed", idIsGroup = false, topics = BookingTopics.FAILED)
    void onFailed(ConsumerRecord<String, BookingEvent> record) {
        handle(record);
    }

    private void handle(ConsumerRecord<String, BookingEvent> record) {
        Header correlation = record.headers().lastHeader(CorrelationIds.HEADER);
        // Same rule as for HTTP headers: a malformed or missing id (another producer, a hand-made record) is replaced
        MDC.put(CorrelationIds.MDC_KEY, CorrelationIds.sanitize(
                correlation != null ? new String(correlation.value(), StandardCharsets.UTF_8) : null));
        try {
            validator.validate(record.value(), record.topic());
            notifications.handle(record.value());
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }
}
