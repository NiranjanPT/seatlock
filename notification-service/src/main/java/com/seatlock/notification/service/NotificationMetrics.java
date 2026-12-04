package com.seatlock.notification.service;

import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.events.BookingTopics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * <ul>
 *   <li>{@code seatlock_emails_sent_total{type}}: emails accepted by the SMTP server.</li>
 *   <li>{@code seatlock_emails_failed_total{type}}: failed send attempts (each retry counts).</li>
 *   <li>{@code seatlock_notifications_dead_lettered_total{topic}}: records parked on a DLT. Alert on any increase.</li>
 *   <li>{@code seatlock_notifications_duplicates_total}: redelivered events skipped by deduplication.</li>
 * </ul>
 */
@Component
public class NotificationMetrics {

    private final MeterRegistry registry;

    public NotificationMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Every series up front, at 0
        for (BookingEventType type : BookingEventType.values()) {
            sentCounter(type);
            failedCounter(type);
        }
        BookingTopics.ALL.forEach(this::deadLetteredCounter);
        duplicatesCounter();
    }

    public void sent(BookingEventType type) {
        sentCounter(type).increment();
    }

    public void failed(BookingEventType type) {
        failedCounter(type).increment();
    }

    public void deadLettered(String topic) {
        deadLetteredCounter(topic).increment();
    }

    public void duplicate() {
        duplicatesCounter().increment();
    }

    private Counter sentCounter(BookingEventType type) {
        return Counter.builder("seatlock.emails.sent").description("Emails sent")
                .tag("type", tag(type)).register(registry);
    }

    private Counter failedCounter(BookingEventType type) {
        return Counter.builder("seatlock.emails.failed").description("Email send attempts that failed")
                .tag("type", tag(type)).register(registry);
    }

    private Counter deadLetteredCounter(String topic) {
        return Counter.builder("seatlock.notifications.dead.lettered")
                .description("Records moved to a dead-letter topic").tag("topic", topic).register(registry);
    }

    private Counter duplicatesCounter() {
        return Counter.builder("seatlock.notifications.duplicates")
                .description("Redelivered events skipped because they were already handled").register(registry);
    }

    private static String tag(BookingEventType type) {
        return type.name().toLowerCase(Locale.ROOT);
    }
}
