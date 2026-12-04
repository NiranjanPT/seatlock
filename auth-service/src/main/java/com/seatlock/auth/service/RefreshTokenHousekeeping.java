package com.seatlock.auth.service;

import com.seatlock.auth.repository.RefreshTokenRepository;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes expired refresh tokens. Every login and every refresh adds a row (rotation never updates a token into a new
 * one), so without this the table grows forever: a client refreshing every 15 minutes adds about 670 rows a week.
 *
 * <p>A plain {@code DELETE ... WHERE expires_at < now}: idempotent, so it is safe to run on every replica at once
 * without a distributed lock (the same approach as booking's {@code HousekeepingScheduler}). The index on
 * {@code expires_at} (V3) keeps it from scanning the table.
 */
@Component
public class RefreshTokenHousekeeping {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenHousekeeping.class);

    private final RefreshTokenRepository refreshTokens;
    private final Clock clock;

    public RefreshTokenHousekeeping(RefreshTokenRepository refreshTokens, Clock clock) {
        this.refreshTokens = refreshTokens;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${seatlock.housekeeping.interval}",
            initialDelayString = "${seatlock.housekeeping.interval}")
    public void run() {
        int deleted = refreshTokens.deleteExpiredBefore(clock.instant());
        if (deleted > 0) {
            log.info("Housekeeping deleted {} expired refresh token(s)", deleted);
        }
    }
}
