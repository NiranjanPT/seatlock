package com.seatlock.booking.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.outbox.*}: the transactional outbox relay and the Kafka topics it publishes to.
 *
 * @param relay         the scheduled job that publishes unsent events
 * @param sendTimeout   longest wait for Kafka to acknowledge one event before the batch stops and is retried
 * @param retention     sent events are deleted after this long
 * @param topicReplicas replication factor of the booking topics (1 on the single local broker, 3 in production)
 */
@Validated
@ConfigurationProperties("seatlock.outbox")
public record OutboxProperties(
        @NotNull @Valid Relay relay,
        @NotNull Duration sendTimeout,
        @NotNull Duration retention,
        @Min(1) short topicReplicas) {

    /**
     * @param enabled   run the relay in this instance (safe on every replica at once: SKIP LOCKED)
     * @param interval  pause between two runs
     * @param batchSize most events published per run
     */
    public record Relay(boolean enabled, @NotNull Duration interval, @Min(1) int batchSize) {
    }
}
