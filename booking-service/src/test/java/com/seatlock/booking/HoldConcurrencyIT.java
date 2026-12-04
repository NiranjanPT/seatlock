package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.SeatLocks;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The double-booking proof: many users hold the same seats at the same instant, through real HTTP, and afterwards
 * PostgreSQL and Redis must agree on exactly one winner with no partial holds.
 *
 * <p>Requests are prepared first (tokens signed, bodies built), every thread then waits on a start gate
 * ({@link CountDownLatch}) and all are released together, so they really overlap.
 */
class HoldConcurrencyIT extends AbstractIntegrationTest {

    private static final URI SEATS_UNAVAILABLE = URI.create("urn:seatlock:problem:seats-unavailable");

    @Autowired
    JsonMapper json;

    @Autowired
    StringRedisTemplate redis;

    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @Test
    void hundredUsersHoldingTheSameSeatProduceExactlyOneHold() throws Exception {
        ShowSeatingInfo show = catalog.newShow();

        Race race = race(show.showId(), 100, i -> List.of("A1"));

        System.out.printf("[HoldConcurrencyIT] 100 parallel holds on seat A1: %d x 201, %d x 409 in %d ms%n",
                race.count(201), race.count(409), race.millis());
        assertThat(race.count(201)).isEqualTo(1);
        assertThat(race.count(409)).isEqualTo(99);
        for (Result loser : race.withStatus(409)) {
            assertThat(loser.contentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(loser.json().path("type").asString()).isEqualTo(SEATS_UNAVAILABLE.toString());
            assertThat(seatIds(loser.json())).containsExactly("A1");
        }

        UUID winner = UUID.fromString(race.withStatus(201).getFirst().json().path("holdId").asString());
        // PostgreSQL: one HELD seat, owned by the winner, and only the winner's hold row exists
        assertThat(heldSeats(show.showId())).containsExactly("A1");
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", winner));
        assertThat(holdsOfShow(show.showId())).containsExactly(winner);
        // Redis agrees: the lock's value is the winning holdId, with a TTL
        assertThat(locks.holderOf(show.showId(), "A1")).isEqualTo(winner.toString());
        assertThat(redis.getExpire(SeatLocks.key(show.showId(), "A1"))).isPositive();
        // And catalog was asked once, not 100 times (the cache collapses concurrent misses)
        assertThat(catalog.requestsFor(show.showId())).hasSize(1);
    }

    @Test
    void overlappingMultiSeatHoldsHaveOneWinnerAndNoPartialHolds() throws Exception {
        ShowSeatingInfo show = catalog.newShow();

        // Half the users want A1+A2, the other half A2+A3: every pair of requests overlaps on A2
        Race race = race(show.showId(), 50, i -> i % 2 == 0 ? List.of("A1", "A2") : List.of("A2", "A3"));

        System.out.printf("[HoldConcurrencyIT] 50 parallel overlapping holds (A1+A2 vs A2+A3): %d x 201, %d x 409 "
                + "in %d ms%n", race.count(201), race.count(409), race.millis());
        assertThat(race.count(201)).isEqualTo(1);
        assertThat(race.count(409)).isEqualTo(49);
        for (Result loser : race.withStatus(409)) {
            assertThat(seatIds(loser.json())).contains("A2");
        }

        JsonNode winner = race.withStatus(201).getFirst().json();
        UUID winningHold = UUID.fromString(winner.path("holdId").asString());
        List<String> winningSeats = seatIds(winner);
        String otherSeat = winningSeats.contains("A1") ? "A3" : "A1";

        // Exactly the winner's two seats are held; the loser side's extra seat is free in both stores
        assertThat(heldSeats(show.showId())).containsExactlyInAnyOrderElementsOf(winningSeats);
        for (String seat : winningSeats) {
            assertThat(seatRow(show.showId(), seat)).isEqualTo(new SeatRow("HELD", winningHold));
            assertThat(locks.holderOf(show.showId(), seat)).isEqualTo(winningHold.toString());
        }
        assertThat(seatRow(show.showId(), otherSeat)).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(locks.holderOf(show.showId(), otherSeat)).isNull();
        assertThat(holdsOfShow(show.showId())).containsExactly(winningHold);
    }

    /**
     * Layer 2 on its own: Redis "forgets" a lock (eviction, failover to a replica that missed the write), so a second
     * user passes the Redis gate. PostgreSQL must still refuse, and the second user's Redis locks must be given back.
     */
    @Test
    void whenRedisLosesALockTheDatabaseStillRefusesTheSecondHolder() {
        ShowSeatingInfo show = catalog.newShow();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        HoldResponse first = hold(alice, show.showId(), "A1");
        redis.delete(SeatLocks.key(show.showId(), "A1"));

        postHold(bob, show.showId(), "A1", "A2")
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.type").isEqualTo(SEATS_UNAVAILABLE.toString())
                .jsonPath("$.seatIds").isEqualTo(List.of("A1"));

        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", first.holdId()));
        // Bob's transaction rolled back completely: no partial hold of A2, no hold row
        assertThat(seatRow(show.showId(), "A2")).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(holdsOfShow(show.showId())).containsExactly(first.holdId());
        // ...and the locks Bob's request took in Redis were released again (compensation)
        assertThat(locks.holderOf(show.showId(), "A1")).isNull();
        assertThat(locks.holderOf(show.showId(), "A2")).isNull();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Fires one hold request per user, all released at the same instant, and collects the responses. */
    private Race race(UUID showId, int users, IntFunction<List<String>> seatsOfUser) throws Exception {
        List<HttpRequest> requests = new ArrayList<>();
        for (int i = 0; i < users; i++) {
            String body = json.writeValueAsString(Map.of("seatIds", seatsOfUser.apply(i)));
            requests.add(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/shows/" + showId
                            + "/holds"))
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(UUID.randomUUID())))
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build());
        }

        CountDownLatch ready = new CountDownLatch(users);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(users)) {
            List<Future<Result>> futures = new ArrayList<>();
            for (HttpRequest request : requests) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                    return new Result(response.statusCode(),
                            response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""),
                            json.readTree(response.body()));
                }));
            }
            ready.await();
            long began = System.nanoTime();
            start.countDown();
            List<Result> results = new ArrayList<>();
            for (Future<Result> future : futures) {
                results.add(future.get());
            }
            return new Race(results, (System.nanoTime() - began) / 1_000_000);
        }
    }

    private record Result(int status, String contentType, JsonNode json) {
    }

    private record Race(List<Result> results, long millis) {

        long count(int status) {
            return results.stream().filter(r -> r.status() == status).count();
        }

        List<Result> withStatus(int status) {
            return results.stream().filter(r -> r.status() == status).toList();
        }
    }

    private static List<String> seatIds(JsonNode node) {
        List<String> seats = new ArrayList<>();
        node.path("seatIds").forEach(seat -> seats.add(seat.asString()));
        return seats;
    }

    private Set<String> heldSeats(UUID showId) {
        return new HashSet<>(jdbc.sql("SELECT seat_id FROM show_seats WHERE show_id = ? AND status = 'HELD'")
                .param(showId).query(String.class).list());
    }

    private List<UUID> holdsOfShow(UUID showId) {
        return jdbc.sql("SELECT id FROM seat_holds WHERE show_id = ?").param(showId).query(UUID.class).list();
    }
}
