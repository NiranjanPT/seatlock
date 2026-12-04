package com.seatlock.booking;

import static com.seatlock.booking.SeatUpdatesIT.assertNothingMore;
import static com.seatlock.booking.SeatUpdatesIT.next;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.HoldSweeper;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * Expiry is broadcast too. 2-second holds, and the test runs the sweeper itself. Same properties as
 * {@link HoldExpiryIT}, so both classes share one application context.
 */
@TestPropertySource(properties = {
        "seatlock.booking.hold-ttl=2s",
        "seatlock.booking.sweeper.enabled=false"})
class SeatUpdatesExpiryIT extends AbstractIntegrationTest {

    @Autowired
    HoldSweeper sweeper;

    private final StompTestClient stomp = new StompTestClient();
    private StompTestClient.Connection watcher;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void connectWatcher() {
        watcher = stomp.connect(port, tokenFor(UUID.randomUUID()));
    }

    @AfterEach
    void disconnect() {
        watcher.close();
        stomp.close();
    }

    /** Until the hold's time is up in both stores: past expiresAt, and the Redis locks gone by TTL. */
    private void awaitExpiry(ShowSeatingInfo show, HoldResponse hold) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() ->
                Instant.now().isAfter(hold.expiresAt())
                        && hold.seatIds().stream().allMatch(seat -> locks.holderOf(show.showId(), seat) == null));
    }

    @Test
    void theSweeperBroadcastsExpired() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");
        assertThat(next(updates)).containsEntry("status", "HELD");

        awaitExpiry(show, hold);
        sweeper.sweepExpiredHolds();

        Map<String, Object> expired = next(updates);
        assertThat(expired).containsEntry("status", "EXPIRED")
                .containsEntry("seatIds", List.of("A1", "A2"))
                .containsEntry("holdId", hold.holdId().toString());
        assertThat(expired.get("heldUntil")).isNull();
        // A second sweep has nothing left to expire for this show
        sweeper.sweepExpiredHolds();
        assertNothingMore(updates);
    }

    /**
     * Bob takes A1 from Alice's expired-but-unswept hold. The late sweep of Alice's hold announces only A2: A1 did not
     * become available, it is Bob's now, and announcing it as EXPIRED would show a held seat as free.
     */
    @Test
    void afterATakeoverTheExpiryNamesOnlyTheSeatsThatBecameFree() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));
        HoldResponse aliceHold = hold(alice, show.showId(), "A1", "A2");
        assertThat(next(updates)).containsEntry("status", "HELD");
        awaitExpiry(show, aliceHold);

        HoldResponse bobHold = hold(bob, show.showId(), "A1");
        assertThat(next(updates)).containsEntry("status", "HELD")
                .containsEntry("seatIds", List.of("A1"))
                .containsEntry("holdId", bobHold.holdId().toString());

        sweeper.sweepExpiredHolds();

        assertThat(next(updates)).containsEntry("status", "EXPIRED")
                .containsEntry("seatIds", List.of("A2"))
                .containsEntry("holdId", aliceHold.holdId().toString());
        assertNothingMore(updates);
    }
}
