package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.api.dto.SeatMapResponse;
import com.seatlock.booking.api.dto.SeatResponse;
import com.seatlock.booking.domain.HoldStatus;
import com.seatlock.booking.domain.SeatStatus;
import com.seatlock.booking.service.SeatLocks;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** The hold API end to end: HTTP → security → service → PostgreSQL + Redis, with catalog stubbed. */
class HoldApiIT extends AbstractIntegrationTest {

    @Autowired
    StringRedisTemplate redis;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void holdingSeatsMarksThemHeldInTheDatabaseAndLocksThemInRedis() {
        ShowSeatingInfo show = catalog.newShow();

        HoldResponse hold = postHold(alice, show.showId(), "B1", "A1")
                .expectStatus().isCreated()
                .expectHeader().valueMatches(HttpHeaders.LOCATION,
                        "/api/v1/shows/" + show.showId() + "/holds/[0-9a-f-]{36}")
                .expectBody(HoldResponse.class).returnResult().getResponseBody();

        assertThat(hold.seatIds()).containsExactly("A1", "B1");
        assertThat(hold.amount()).isEqualByComparingTo("400.00");   // SILVER 150 + GOLD 250
        assertThat(hold.status()).isEqualTo(HoldStatus.ACTIVE);
        assertThat(hold.expiresAt()).isCloseTo(Instant.now().plus(5, ChronoUnit.MINUTES), within(10, ChronoUnit.SECONDS));
        for (String seat : List.of("A1", "B1")) {
            assertThat(seatRow(show.showId(), seat)).isEqualTo(new SeatRow("HELD", hold.holdId()));
            assertThat(locks.holderOf(show.showId(), seat)).isEqualTo(hold.holdId().toString());
            assertThat(redis.getExpire(SeatLocks.key(show.showId(), seat))).isBetween(290L, 300L);
        }
        assertThat(seatRow(show.showId(), "A2").status()).isEqualTo("AVAILABLE");
    }

    @Test
    void theCallersTokenIsForwardedToCatalog() {
        ShowSeatingInfo show = catalog.newShow();

        hold(alice, show.showId(), "A1");

        assertThat(catalog.requestsFor(show.showId())).singleElement()
                .satisfies(request -> {
                    String token = request.getHeader(HttpHeaders.AUTHORIZATION).substring("Bearer ".length());
                    assertThat(jwtService.parseAccessToken(token).userId()).isEqualTo(alice);
                });
    }

    @Test
    void theSeatMapShowsEverySeatInLayoutOrder() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A2");

        SeatMapResponse map = client.get().uri("/api/v1/shows/{id}/seats", show.showId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(bob)))
                .exchange()
                .expectStatus().isOk()
                .expectBody(SeatMapResponse.class).returnResult().getResponseBody();

        assertThat(map.maxSeatsPerHold()).isEqualTo(10);   // MAX_SEATS_PER_HOLD default, for the seat page
        assertThat(map.seats()).extracting(SeatResponse::seatId)
                .containsExactly("A1", "A2", "A3", "A4", "A5", "B1", "B2", "B3", "B4", "B5");
        SeatResponse a2 = map.seats().get(1);
        assertThat(a2.status()).isEqualTo(SeatStatus.HELD);
        assertThat(a2.heldUntil()).isCloseTo(hold.expiresAt(), within(1, ChronoUnit.MILLIS));
        assertThat(map.seats().get(0).status()).isEqualTo(SeatStatus.AVAILABLE);
        assertThat(map.seats().get(0).heldUntil()).isNull();
    }

    @Test
    void aTakenSeatIsRejectedWithTheSeatIdsInTheProblem() {
        ShowSeatingInfo show = catalog.newShow();
        hold(alice, show.showId(), "A1", "A2");

        postHold(bob, show.showId(), "A3", "A2")
                .expectStatus().isEqualTo(409)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:seats-unavailable")
                .jsonPath("$.seatIds").isEqualTo(List.of("A2"));

        // Nothing of Bob's request stuck: A3 is still free everywhere
        assertThat(seatRow(show.showId(), "A3").status()).isEqualTo("AVAILABLE");
        assertThat(locks.holderOf(show.showId(), "A3")).isNull();
    }

    @Test
    void ownersCanReadTheirHoldAndNobodyElseCan() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1");

        client.get().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isOk()
                .expectBody(HoldResponse.class).isEqualTo(hold);

        client.get().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(bob)))
                .exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:forbidden");
        client.delete().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(bob)))
                .exchange()
                .expectStatus().isForbidden();
        assertThat(holdStatus(hold.holdId())).isEqualTo("ACTIVE");
    }

    @Test
    void holdsMeReturnsTheCallersRunningHoldOrNoContent() {
        ShowSeatingInfo show = catalog.newShow();
        getMyHold(alice, show.showId()).expectStatus().isNoContent().expectBody().isEmpty();

        HoldResponse hold = hold(alice, show.showId(), "A2", "A1");

        // The owner gets exactly what POST returned (restoring a hold after a reload)
        getMyHold(alice, show.showId()).expectStatus().isOk().expectBody(HoldResponse.class).isEqualTo(hold);
        // Somebody else, or the same user for another show, has no hold
        getMyHold(bob, show.showId()).expectStatus().isNoContent();
        getMyHold(alice, catalog.newShow().showId()).expectStatus().isNoContent();

        client.delete().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isNoContent();
        getMyHold(alice, show.showId()).expectStatus().isNoContent();
    }

    @Test
    void unknownHoldsAndHoldsOfAnotherShowAreNotFound() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1");

        client.get().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found");
        client.get().uri("/api/v1/shows/{s}/holds/{h}", UUID.randomUUID(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void releasingFreesTheSeatsAndLocksAndIsIdempotent() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");

        for (int attempt = 0; attempt < 2; attempt++) {
            client.delete().uri("/api/v1/shows/{s}/holds/{h}", show.showId(), hold.holdId())
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                    .exchange()
                    .expectStatus().isNoContent();
        }

        assertThat(holdStatus(hold.holdId())).isEqualTo("RELEASED");
        for (String seat : List.of("A1", "A2")) {
            assertThat(seatRow(show.showId(), seat)).isEqualTo(new SeatRow("AVAILABLE", null));
            assertThat(locks.holderOf(show.showId(), seat)).isNull();
        }
        // The seats can be held again, by anyone
        hold(bob, show.showId(), "A1", "A2");
    }

    @Test
    void aUserHasOneActiveHoldPerShow() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse first = hold(alice, show.showId(), "A1");

        postHold(alice, show.showId(), "A2")
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:active-hold-exists")
                .jsonPath("$.holdId").isEqualTo(first.holdId().toString());

        // Another show is fine
        hold(alice, catalog.newShow().showId(), "A1");
    }

    @Test
    void invalidSeatListsAreRejected() {
        ShowSeatingInfo show = catalog.newShow();

        postHold(alice, show.showId()).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.seatIds").isEqualTo("must contain at least one seat");
        postHold(alice, show.showId(), "a1").expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors['seatIds[0]']").isEqualTo("must be a seat id such as A7");
        postHold(alice, show.showId(), "A1", "A1").expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                .jsonPath("$.errors.seatIds").isEqualTo("Each seat may appear only once");
        postHold(alice, show.showId(), "A1", "A2", "A3", "A4", "A5", "B1", "B2", "B3", "B4", "B5", "C1")
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.seatIds").isEqualTo("At most 10 seats can be held at once");
        postHold(alice, show.showId(), "A1", "C9").expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.seatIds").isEqualTo("Not seats of this show: C9");
    }

    @Test
    void unknownStartedAndUnreachableShows() {
        postHold(alice, catalog.missingShow(), "A1")
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found");

        ShowSeatingInfo started = catalog.newShow(Instant.now().minus(10, ChronoUnit.MINUTES));
        postHold(alice, started.showId(), "A1")
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:show-started");

        postHold(alice, catalog.brokenShow(), "A1")
                .expectStatus().isEqualTo(503)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:catalog-unavailable");
    }

    @Test
    void everyEndpointNeedsAToken() {
        UUID showId = catalog.newShow().showId();

        client.get().uri("/api/v1/shows/{id}/seats", showId).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        client.post().uri("/api/v1/shows/{id}/holds", showId)
                .contentType(MediaType.APPLICATION_JSON).body("{\"seatIds\":[\"A1\"]}")
                .header("X-User-Id", alice.toString())   // gateway-style headers are never trusted alone
                .exchange()
                .expectStatus().isUnauthorized();
        client.get().uri("/api/v1/shows/{id}/holds/me", showId)
                .header("X-User-Id", alice.toString())
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void holdOutcomesAndActiveHoldsAreExposedToPrometheus() {
        ShowSeatingInfo show = catalog.newShow();
        hold(alice, show.showId(), "A1");
        postHold(bob, show.showId(), "A1").expectStatus().isEqualTo(409);

        String metrics = client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(metrics)
                .containsPattern("seatlock_seat_holds_active\\{application=\"booking-service\"} [1-9]")
                .contains("seatlock_hold_requests_total{application=\"booking-service\",outcome=\"held\"}")
                .contains("seatlock_hold_requests_total{application=\"booking-service\",outcome=\"seats_unavailable\"}")
                .contains("seatlock_holds_closed_total{application=\"booking-service\",reason=\"expired\"}")
                .contains("seatlock_hold_redis_fallbacks_total");
    }

    private RestTestClient.ResponseSpec getMyHold(UUID userId, UUID showId) {
        return client.get().uri("/api/v1/shows/{s}/holds/me", showId)
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(userId)))
                .exchange();
    }
}
