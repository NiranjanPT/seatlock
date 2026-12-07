package com.seatlock.booking.service;

import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.common.events.BookingTopics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Outbox metrics:
 * <ul>
 *   <li>{@code seatlock_outbox_pending}: events written but not yet published (from the database, global). Near 0
 *       normally; a steady rise means Kafka is unreachable. Alert on it.</li>
 *   <li>{@code seatlock_outbox_oldest_pending_age_seconds}: how long the oldest unpublished event has waited (from the
 *       database, global; 0 when the outbox is drained). Normally below a second; a value that keeps growing means an
 *       event is stuck even if the count looks small. Alert on it (OutboxBacklogOld).</li>
 *   <li>{@code seatlock_outbox_published_total{topic}}: events acknowledged by Kafka.</li>
 *   <li>{@code seatlock_outbox_publish_failures_total}: publish attempts that failed (retried by the next run).</li>
 * </ul>
 */
@Component
public class OutboxMetrics {

    private final MeterRegistry registry;

    public OutboxMetrics(MeterRegistry registry, OutboxRepository outbox) {
        this.registry = registry;
        Gauge.builder("seatlock.outbox.pending", outbox::countUnsent)
                .description("Outbox events not yet published to Kafka (all replicas)")
                .register(registry);
        Gauge.builder("seatlock.outbox.oldest.pending.age", outbox::oldestUnsentAgeSeconds)
                .description("Age of the oldest outbox event not yet published to Kafka, 0 when none (all replicas)")
                .baseUnit("seconds")
                .register(registry);
        // Register every series up front (at 0), so dashboards show 0 instead of "no data"
        BookingTopics.ALL.forEach(this::publishedCounter);
        failures();
    }

    public void published(String topic) {
        publishedCounter(topic).increment();
    }

    public void publishFailed() {
        failures().increment();
    }

    private Counter publishedCounter(String topic) {
        return Counter.builder("seatlock.outbox.published")
                .description("Outbox events published to Kafka")
                .tag("topic", topic)
                .register(registry);
    }

    private Counter failures() {
        return Counter.builder("seatlock.outbox.publish.failures")
                .description("Outbox publish attempts that failed and will be retried")
                .register(registry);
    }
}
