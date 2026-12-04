package com.seatlock.booking.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link CheckoutRecovery} every {@code seatlock.checkout.recovery.interval}. Switched off with
 * {@code seatlock.checkout.recovery.enabled=false}.
 */
@Component
@ConditionalOnProperty(name = "seatlock.checkout.recovery.enabled", havingValue = "true", matchIfMissing = true)
public class CheckoutRecoveryScheduler {

    private final CheckoutRecovery recovery;

    public CheckoutRecoveryScheduler(CheckoutRecovery recovery) {
        this.recovery = recovery;
    }

    @Scheduled(fixedDelayString = "${seatlock.checkout.recovery.interval}",
            initialDelayString = "${seatlock.checkout.recovery.interval}")
    public void run() {
        recovery.recoverStaleCheckouts();
        recovery.retryPendingRefunds();
    }
}
