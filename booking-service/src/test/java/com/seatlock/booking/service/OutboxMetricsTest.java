package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.common.events.BookingTopics;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class OutboxMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final OutboxRepository outbox = mock(OutboxRepository.class);

    @Test
    void gaugesReadTheDatabaseAtScrapeTime() {
        new OutboxMetrics(registry, outbox);
        Gauge pending = registry.get("seatlock.outbox.pending").gauge();
        Gauge age = registry.get("seatlock.outbox.oldest.pending.age").gauge();

        when(outbox.countUnsent()).thenReturn(3L);
        when(outbox.oldestUnsentAgeSeconds()).thenReturn(42.5);
        assertThat(pending.value()).isEqualTo(3.0);
        assertThat(age.value()).isEqualTo(42.5);

        // Drained: the next scrape says so, there is no cached value
        when(outbox.countUnsent()).thenReturn(0L);
        when(outbox.oldestUnsentAgeSeconds()).thenReturn(0.0);
        assertThat(pending.value()).isZero();
        assertThat(age.value()).isZero();
    }

    /** Prometheus appends the base unit: seatlock_outbox_oldest_pending_age_seconds. */
    @Test
    void theAgeIsInSeconds() {
        new OutboxMetrics(registry, outbox);

        assertThat(registry.get("seatlock.outbox.oldest.pending.age").gauge().getId().getBaseUnit())
                .isEqualTo("seconds");
    }

    /** Low cardinality: the age has no tags at all, the counters only the closed set of topics. */
    @Test
    void everySeriesExistsFromStartupWithClosedTagValues() {
        new OutboxMetrics(registry, outbox);

        assertThat(registry.get("seatlock.outbox.oldest.pending.age").gauge().getId().getTags()).isEmpty();
        assertThat(registry.get("seatlock.outbox.published").counters()).hasSize(BookingTopics.ALL.size());
        assertThat(registry.get("seatlock.outbox.publish.failures").counter().count()).isZero();
    }
}
