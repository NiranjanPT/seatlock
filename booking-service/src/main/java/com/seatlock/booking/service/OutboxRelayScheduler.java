package com.seatlock.booking.service;

import com.seatlock.booking.config.OutboxProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link OutboxRelay} every {@code seatlock.outbox.relay.interval}; while a run publishes a full batch, the next
 * batch follows immediately. Switched off with {@code seatlock.outbox.relay.enabled=false}.
 */
@Component
@ConditionalOnProperty(name = "seatlock.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelayScheduler {

    /** Upper bound on back-to-back batches per run, so one run cannot monopolise its scheduler thread forever. */
    private static final int MAX_BATCHES_PER_RUN = 10;

    private final OutboxRelay relay;
    private final int batchSize;

    public OutboxRelayScheduler(OutboxRelay relay, OutboxProperties properties) {
        this.relay = relay;
        this.batchSize = properties.relay().batchSize();
    }

    @Scheduled(fixedDelayString = "${seatlock.outbox.relay.interval}",
            initialDelayString = "${seatlock.outbox.relay.interval}")
    public void run() {
        for (int i = 0; i < MAX_BATCHES_PER_RUN && relay.publishBatch() == batchSize; i++) {
            // keep going while there is a backlog
        }
    }
}
