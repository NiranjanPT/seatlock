package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.SeatEventPublisher;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;

/**
 * End to end: a REST call changes seats, and a STOMP subscriber on {@code /topic/shows/{showId}/seats} receives the
 * update, through the real path (after commit → Redis channel → this instance's broker → WebSocket).
 */
class SeatUpdatesIT extends AbstractIntegrationTest {

    @Autowired
    StringRedisTemplate redis;

    private final StompTestClient stomp = new StompTestClient();
    private StompTestClient.Connection watcher;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void connectWatcher() {
        // Someone looking at the seat map: a different user from the ones holding seats
        watcher = stomp.connect(port, tokenFor(UUID.randomUUID()));
    }

    @AfterEach
    void disconnect() {
        watcher.close();
        stomp.close();
    }

    static Map<String, Object> next(BlockingQueue<Map<String, Object>> updates) throws InterruptedException {
        Map<String, Object> update = updates.poll(StompTestClient.TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(update).as("a seat update within %s", StompTestClient.TIMEOUT).isNotNull();
        return update;
    }

    static void assertNothingMore(BlockingQueue<Map<String, Object>> updates) throws InterruptedException {
        assertThat(updates.poll(1, TimeUnit.SECONDS)).as("no further update").isNull();
    }

    private void release(UUID userId, UUID showId, UUID holdId) {
        client.delete().uri("/api/v1/shows/{showId}/holds/{holdId}", showId, holdId)
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(userId)))
                .exchange()
                .expectStatus().isNoContent();
    }

    @Test
    void aHoldIsBroadcastAsHeldAndItsReleaseAsReleased() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));

        HoldResponse hold = hold(alice, show.showId(), "A2", "A1");

        Map<String, Object> held = next(updates);
        // Exactly these fields: no user id, email or name of the holder
        assertThat(held).containsOnlyKeys("eventId", "showId", "seatIds", "status", "holdId", "heldUntil",
                "occurredAt");
        assertThat(held).containsEntry("showId", show.showId().toString())
                .containsEntry("seatIds", List.of("A1", "A2"))
                .containsEntry("status", "HELD")
                .containsEntry("holdId", hold.holdId().toString());
        assertThat(Instant.parse((String) held.get("heldUntil"))).isEqualTo(hold.expiresAt());
        assertThat(held.get("occurredAt")).isNotNull();
        assertThat(held.toString()).doesNotContain(alice.toString());

        release(alice, show.showId(), hold.holdId());

        Map<String, Object> released = next(updates);
        assertThat(released).containsEntry("status", "RELEASED")
                .containsEntry("seatIds", List.of("A1", "A2"))
                .containsEntry("holdId", hold.holdId().toString());
        assertThat(released.get("heldUntil")).isNull();
        assertThat(released.get("eventId")).isNotEqualTo(held.get("eventId"));

        // Releasing again is a no-op (204) and announces nothing
        release(alice, show.showId(), hold.holdId());
        assertNothingMore(updates);
    }

    @Test
    void subscribersOfAnotherShowReceiveNothing() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        ShowSeatingInfo otherShow = catalog.newShow();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));
        BlockingQueue<Map<String, Object>> otherUpdates = subscribe(watcher, seatTopic(otherShow.showId()));

        hold(alice, show.showId(), "B1");

        assertThat(next(updates)).containsEntry("seatIds", List.of("B1"));
        assertNothingMore(otherUpdates);
    }

    /**
     * Updates are sent only after the commit. Here Redis has lost A1's lock, so Bob's hold gets through Redis, inserts
     * its row and is then refused by the database (409) and rolled back: subscribers must hear nothing about it.
     */
    @Test
    void aRolledBackHoldIsNeverAnnounced() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));
        HoldResponse aliceHold = hold(alice, show.showId(), "A1");
        assertThat(next(updates)).containsEntry("status", "HELD");
        locks.releaseQuietly(show.showId(), List.of("A1"), aliceHold.holdId());   // the lost lock

        postHold(bob, show.showId(), "A1").expectStatus().isEqualTo(409);

        assertNothingMore(updates);
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", aliceHold.holdId()));
    }

    /** Another replica published an update: it reaches this instance's subscribers through the Redis channel. */
    @Test
    void anUpdatePublishedOnTheRedisChannelByAnotherReplicaIsDelivered() throws InterruptedException {
        UUID showId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        UUID holdId = UUID.randomUUID();
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(showId));

        redis.convertAndSend(SeatEventPublisher.CHANNEL, """
                {"eventId":"%s","showId":"%s","seatIds":["C3","C4"],"status":"BOOKED","holdId":"%s",
                 "heldUntil":null,"occurredAt":"2026-12-04T10:00:00Z"}""".formatted(eventId, showId, holdId));

        assertThat(next(updates)).containsEntry("eventId", eventId.toString())
                .containsEntry("seatIds", List.of("C3", "C4"))
                .containsEntry("status", "BOOKED")
                .containsEntry("holdId", holdId.toString())
                .containsEntry("occurredAt", "2026-12-04T10:00:00Z");
        assertNothingMore(updates);
    }
}
