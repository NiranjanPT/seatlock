package com.seatlock.booking.service;

import com.seatlock.booking.config.CheckoutProperties;
import com.seatlock.booking.repository.IdempotencyKeyRepository;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes bookkeeping rows that are no longer needed: idempotency keys older than their retention (clients retry
 * within minutes). Plain {@code DELETE ... WHERE created_at < ?}: idempotent, safe on every replica.
 */
@Component
public class HousekeepingScheduler {

    private static final Logger log = LoggerFactory.getLogger(HousekeepingScheduler.class);

    private final IdempotencyKeyRepository idempotencyKeys;
    private final CheckoutProperties checkout;
    private final Clock clock;

    public HousekeepingScheduler(IdempotencyKeyRepository idempotencyKeys, CheckoutProperties checkout, Clock clock) {
        this.idempotencyKeys = idempotencyKeys;
        this.checkout = checkout;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${seatlock.housekeeping.interval}",
            initialDelayString = "${seatlock.housekeeping.interval}")
    public void run() {
        int keys = idempotencyKeys.deleteCreatedBefore(clock.instant().minus(checkout.idempotencyRetention()));
        if (keys > 0) {
            log.info("Housekeeping deleted {} idempotency key(s)", keys);
        }
    }
}
