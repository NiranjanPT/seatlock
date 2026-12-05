package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.HoldSweeper;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;

/**
 * Hold expiry with a 2-second TTL. The scheduled sweeper is off here and the test calls it itself, so every step
 * happens in a known order. (This is a separate application context with its own containers, because the TTL differs.)
 */
@TestPropertySource(properties = {
        "seatlock.booking.hold-ttl=2s",
        "seatlock.booking.sweeper.enabled=false"})
class HoldExpiryIT extends AbstractIntegrationTest {

    @Autowired
    HoldSweeper sweeper;

    @Autowired
    MeterRegistry meterRegistry;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    /** Until the hold's time is up in both stores: past expiresAt, and the Redis lock gone by TTL. */
    private void awaitExpiry(ShowSeatingInfo show, HoldResponse hold, String seatId) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() ->
                Instant.now().isAfter(hold.expiresAt()) && locks.holderOf(show.showId(), seatId) == null);
    }

    private double gauge() {
        return meterRegistry.get("seatlock.seat.holds.active").gauge().value();
    }

    private double expiredCount() {
        return meterRegistry.get("seatlock.holds.closed").tag("reason", "expired").counter().count();
    }

    @Test
    void theSweeperExpiresAHoldAndFreesItsSeats() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");
        assertThat(gauge()).isGreaterThanOrEqualTo(1);
        double expiredBefore = expiredCount();

        awaitExpiry(show, hold, "A1");
        // Not running any more, even though the sweeper has not marked it yet
        assertThat(gauge()).isZero();
        assertThat(holdStatus(hold.holdId())).isEqualTo("ACTIVE");

        assertThat(sweeper.sweepExpiredHolds()).isGreaterThanOrEqualTo(1);

        assertThat(holdStatus(hold.holdId())).isEqualTo("EXPIRED");
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(seatRow(show.showId(), "A2")).isEqualTo(new SeatRow("AVAILABLE", null));
        // At least ours (the sweep may also have expired holds left by other tests in this context)
        assertThat(expiredCount()).isGreaterThanOrEqualTo(expiredBefore + 1);
        // A second sweep finds nothing to do for it
        sweeper.sweepExpiredHolds();
        assertThat(holdStatus(hold.holdId())).isEqualTo("EXPIRED");
        // Free for anyone again
        hold(bob, show.showId(), "A1");
    }

    /**
     * "Lock expired but the DB still says HELD": a new hold takes over the seat before the sweeper runs, and the late
     * sweep of the old hold must not free the new hold's seat or delete its Redis lock (compare-and-delete).
     */
    @Test
    void aSeatOfAnExpiredButUnsweptHoldCanBeTakenAndTheLateSweepLeavesItAlone() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse old = hold(alice, show.showId(), "A1");
        awaitExpiry(show, old, "A1");
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", old.holdId()));

        HoldResponse fresh = hold(bob, show.showId(), "A1");

        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", fresh.holdId()));
        assertThat(holdStatus(old.holdId())).isEqualTo("ACTIVE");

        sweeper.sweepExpiredHolds();

        assertThat(holdStatus(old.holdId())).isEqualTo("EXPIRED");
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", fresh.holdId()));
        assertThat(locks.holderOf(show.showId(), "A1")).isEqualTo(fresh.holdId().toString());
        assertThat(holdStatus(fresh.holdId())).isEqualTo("ACTIVE");
    }

    @Test
    void aUsersOwnExpiredHoldDoesNotBlockTheirNextHold() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse old = hold(alice, show.showId(), "A1");
        awaitExpiry(show, old, "A1");

        HoldResponse next = hold(alice, show.showId(), "A3");

        assertThat(holdStatus(old.holdId())).isEqualTo("EXPIRED");
        assertThat(seatRow(show.showId(), "A1").status()).isEqualTo("AVAILABLE");
        assertThat(seatRow(show.showId(), "A3")).isEqualTo(new SeatRow("HELD", next.holdId()));
    }

    @Test
    void anExpiredButUnsweptHoldIsNotRestoredByHoldsMe() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1");
        client.get().uri("/api/v1/shows/{s}/holds/me", show.showId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isOk();

        awaitExpiry(show, hold, "A1");

        // Still ACTIVE in the table (the sweeper is off), but its time is up: the seat page must not show a countdown
        assertThat(holdStatus(hold.holdId())).isEqualTo("ACTIVE");
        client.get().uri("/api/v1/shows/{s}/holds/me", show.showId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isNoContent();
    }
}
