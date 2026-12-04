package com.seatlock.booking.service;

import com.seatlock.booking.config.CheckoutProperties;
import com.seatlock.booking.config.OutboxProperties;
import com.seatlock.booking.repository.IdempotencyKeyRepository;
import com.seatlock.booking.repository.OutboxRepository;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes bookkeeping rows that are no longer needed: idempotency keys older than their retention (clients retry
 * within minutes) and outbox events published longer ago than the outbox retention. Plain {@code DELETE ... WHERE}:
 * idempotent, safe on every replica.
 */
@Component
public class HousekeepingScheduler {

    private static final Logger log = LoggerFactory.getLogger(HousekeepingScheduler.class);

    private final IdempotencyKeyRepository idempotencyKeys;
    private final OutboxRepository outbox;
    private final CheckoutProperties checkout;
    private final OutboxProperties outboxProperties;
    private final Clock clock;

    public HousekeepingScheduler(IdempotencyKeyRepository idempotencyKeys, OutboxRepository outbox,
            CheckoutProperties checkout, OutboxProperties outboxProperties, Clock clock) {
        this.idempotencyKeys = idempotencyKeys;
        this.outbox = outbox;
        this.checkout = checkout;
        this.outboxProperties = outboxProperties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${seatlock.housekeeping.interval}",
            initialDelayString = "${seatlock.housekeeping.interval}")
    public void run() {
        int keys = idempotencyKeys.deleteCreatedBefore(clock.instant().minus(checkout.idempotencyRetention()));
        int events = outbox.deleteSentBefore(clock.instant().minus(outboxProperties.retention()));
        if (keys > 0 || events > 0) {
            log.info("Housekeeping deleted {} idempotency key(s) and {} sent outbox event(s)", keys, events);
        }
    }
}
