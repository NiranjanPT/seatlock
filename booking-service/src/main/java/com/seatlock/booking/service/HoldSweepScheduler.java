package com.seatlock.booking.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link HoldSweeper} every {@code seatlock.booking.sweeper.interval} (fixed delay: the next run starts that long
 * after the previous one finished, so runs never overlap within one instance). Switched off with
 * {@code seatlock.booking.sweeper.enabled=false}, e.g. in tests that call the sweeper themselves.
 *
 * <p>An exception is logged by Spring's scheduler and the next run happens as usual.
 */
@Component
@ConditionalOnProperty(name = "seatlock.booking.sweeper.enabled", havingValue = "true", matchIfMissing = true)
public class HoldSweepScheduler {

    private final HoldSweeper sweeper;

    public HoldSweepScheduler(HoldSweeper sweeper) {
        this.sweeper = sweeper;
    }

    @Scheduled(fixedDelayString = "${seatlock.booking.sweeper.interval}",
            initialDelayString = "${seatlock.booking.sweeper.interval}")
    public void sweep() {
        sweeper.sweepExpiredHolds();
    }
}
