package com.seatlock.booking.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs side effects (Redis lock cleanup, refunds, metrics) only once the current database transaction has committed:
 * if it rolls back, they never happen. Used where a step can also be part of a larger transaction (a hold closed
 * inside checkout's compensation), so "after my commit" must mean "after the outer commit".
 */
final class AfterCommit {

    private static final Logger log = LoggerFactory.getLogger(AfterCommit.class);

    private AfterCommit() {
    }

    /**
     * @throws IllegalStateException if no transaction is active (the side effect would otherwise be silently lost)
     */
    static void run(Runnable action) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AfterCommit.run needs an active transaction");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // The data is committed already; a failing side effect must not surface as a failed request
                try {
                    action.run();
                } catch (RuntimeException e) {
                    log.warn("After-commit action failed: {}", e.toString());
                }
            }
        });
    }
}
