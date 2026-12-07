package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.booking.service.TicketCodes;
import com.seatlock.common.catalog.ShowSeatingInfo;
import com.seatlock.common.web.CorrelationIds;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checkout end to end through HTTP: the saga's success and compensation paths, idempotency keys, and reading bookings.
 * Payment is the application's mock provider behind {@link TestPaymentGateway}.
 */
class CheckoutApiIT extends AbstractIntegrationTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final StompTestClient stomp = new StompTestClient();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @AfterEach
    void closeStomp() {
        stomp.close();
    }

    private EntityExchangeResult<byte[]> checkoutRaw(UUID userId, String key, UUID holdId, PaymentSimulation sim) {
        return postCheckout(userId, key, holdId, sim).expectBody().returnResult();
    }

    private Map<String, Object> body(EntityExchangeResult<byte[]> result) {
        return json.readValue(result.getResponseBody(), Map.class);
    }

    @Test
    void successfulCheckoutConfirmsTheBookingAndBooksTheSeats() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        StompTestClient.Connection watcher = stomp.connect(port, tokenFor(UUID.randomUUID()));
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));
        HoldResponse hold = hold(alice, show.showId(), "A2", "A1");
        assertThat(SeatUpdatesIT.next(updates)).containsEntry("status", "HELD");

        EntityExchangeResult<BookingResponse> result = postCheckout(alice, UUID.randomUUID().toString(),
                hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isCreated()
                .expectHeader().valueEquals("Idempotent-Replayed", "false")
                .expectBody(BookingResponse.class).returnResult();
        BookingResponse booking = result.getResponseBody();

        assertThat(booking).isNotNull();
        assertThat(result.getResponseHeaders().getLocation())
                .hasToString("/api/v1/bookings/" + booking.bookingId());
        assertThat(booking.status().name()).isEqualTo("CONFIRMED");
        assertThat(booking.ticketCode()).matches(TicketCodes.PATTERN);
        assertThat(booking.seatIds()).containsExactly("A1", "A2");
        assertThat(booking.amount()).isEqualByComparingTo(new BigDecimal("300.00"));
        assertThat(booking.currency()).isEqualTo("INR");
        assertThat(booking.movieTitle()).isEqualTo(CatalogStub.MOVIE_TITLE);
        assertThat(booking.theatreName()).isEqualTo(CatalogStub.THEATRE_NAME);
        assertThat(booking.showStartTime()).isEqualTo(show.startTime());
        assertThat(booking.refundStatus().name()).isEqualTo("NONE");
        assertThat(booking.failureReason()).isNull();

        // Seats BOOKED in the database, the hold converted, the Redis locks gone (the DB guard protects them now)
        assertThat(seatRow(show.showId(), "A1").status()).isEqualTo("BOOKED");
        assertThat(seatRow(show.showId(), "A2").status()).isEqualTo("BOOKED");
        assertThat(holdStatus(hold.holdId())).isEqualTo("CONVERTED");
        assertThat(locks.holderOf(show.showId(), "A1")).isNull();
        assertThat(locks.holderOf(show.showId(), "A2")).isNull();

        // Payment happened exactly once, outside any database transaction
        assertThat(payments.charges(booking.bookingId())).isEqualTo(1);
        assertThat(payments.transactionOpenDuringCharge(booking.bookingId())).isFalse();

        // Live update for the seat map, and the Kafka event in the outbox
        Map<String, Object> booked = SeatUpdatesIT.next(updates);
        assertThat(booked).containsEntry("status", "BOOKED").containsEntry("seatIds", List.of("A1", "A2"));
        assertThat(outboxTopics(booking.bookingId())).containsExactly("booking.confirmed");
        Map<String, Object> event = json.readValue(jdbc.sql(
                "SELECT payload::text FROM outbox_events WHERE aggregate_id = ?").param(booking.bookingId())
                .query(String.class).single(), Map.class);
        assertThat(event).containsEntry("type", "CONFIRMED")
                .containsEntry("bookingId", booking.bookingId().toString())
                .containsEntry("email", "user-" + alice + "@example.com")
                .containsEntry("name", "Test User")
                .containsEntry("ticketCode", booking.ticketCode())
                .containsEntry("movieTitle", CatalogStub.MOVIE_TITLE)
                .containsEntry("seatIds", List.of("A1", "A2"));

        // Nobody else can hold a booked seat
        postHold(bob, show.showId(), "A1").expectStatus().isEqualTo(409);
        watcher.close();
    }

    @Test
    void aDeclinedPaymentReleasesTheSeatsAndFailsTheBooking() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B1");

        EntityExchangeResult<byte[]> result = checkoutRaw(alice, UUID.randomUUID().toString(), hold.holdId(),
                PaymentSimulation.FAILURE);

        assertThat(result.getStatus().value()).isEqualTo(402);
        assertThat(result.getResponseHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        Map<String, Object> problem = body(result);
        assertThat(problem).containsEntry("type", "urn:seatlock:problem:payment-declined")
                .containsEntry("status", 402)
                .containsEntry("failureReason", "PAYMENT_DECLINED");
        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));

        // Compensation: booking FAILED (nothing was charged, so no refund), hold RELEASED, seats free in both stores
        assertThat(bookingStatus(bookingId)).isEqualTo("FAILED");
        assertThat(refundStatus(bookingId)).isEqualTo("NONE");
        assertThat(holdStatus(hold.holdId())).isEqualTo("RELEASED");
        assertThat(seatRow(show.showId(), "B1").status()).isEqualTo("AVAILABLE");
        assertThat(locks.holderOf(show.showId(), "B1")).isNull();
        assertThat(outboxTopics(bookingId)).containsExactly("booking.failed");

        // The seat can be held (and bought) by someone else right away
        HoldResponse bobsHold = hold(bob, show.showId(), "B1");
        assertThat(checkout(bob, bobsHold.holdId()).status().name()).isEqualTo("CONFIRMED");
    }

    @Test
    void aPaymentProviderErrorRefundsToBeSafeAndReleasesTheSeats() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A3");
        payments.failCharges();

        EntityExchangeResult<byte[]> result = checkoutRaw(alice, UUID.randomUUID().toString(), hold.holdId(),
                PaymentSimulation.SUCCESS);

        assertThat(result.getStatus().value()).isEqualTo(502);
        Map<String, Object> problem = body(result);
        assertThat(problem).containsEntry("type", "urn:seatlock:problem:payment-error")
                .containsEntry("failureReason", "PAYMENT_ERROR");
        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));
        // The outcome was unknown, so a refund was made (a no-op at the provider, nothing had been charged)
        assertThat(payments.refundCalls(bookingId)).isEqualTo(1);
        assertThat(refundStatus(bookingId)).isEqualTo("REFUNDED");
        assertThat(seatRow(show.showId(), "A3").status()).isEqualTo("AVAILABLE");
    }

    @Test
    void replayingAKeyReturnsTheOriginalResponseWithoutChargingAgain() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A4");
        String key = UUID.randomUUID().toString();

        EntityExchangeResult<byte[]> first = checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS);
        EntityExchangeResult<byte[]> replay = checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS);

        assertThat(first.getStatus().value()).isEqualTo(201);
        assertThat(replay.getStatus().value()).isEqualTo(201);
        assertThat(new String(replay.getResponseBody(), StandardCharsets.UTF_8))
                .isEqualTo(new String(first.getResponseBody(), StandardCharsets.UTF_8));
        assertThat(replay.getResponseHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getResponseHeaders().getLocation()).isEqualTo(first.getResponseHeaders().getLocation());
        UUID bookingId = UUID.fromString((String) body(first).get("bookingId"));
        assertThat(payments.charges(bookingId)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM bookings WHERE hold_id = ?").param(hold.holdId())
                .query(Long.class).single()).isEqualTo(1);

        // Still the original response after the booking changed: what the first request got, byte for byte
        jdbc.sql("UPDATE bookings SET status = 'CANCELLED', cancelled_at = now(), refund_status = 'PENDING'"
                + " WHERE id = ?").param(bookingId).update();
        EntityExchangeResult<byte[]> later = checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS);
        assertThat(later.getResponseBody()).isEqualTo(first.getResponseBody());
    }

    @Test
    void replayingADeclinedCheckoutReturnsTheSameProblem() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A5");
        String key = UUID.randomUUID().toString();

        EntityExchangeResult<byte[]> first = checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.FAILURE);
        EntityExchangeResult<byte[]> replay = checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.FAILURE);

        assertThat(replay.getStatus().value()).isEqualTo(402);
        assertThat(replay.getResponseBody()).isEqualTo(first.getResponseBody());
        assertThat(replay.getResponseHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
    }

    @Test
    void theSameKeyForADifferentRequestIsRejected() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B2");
        String key = UUID.randomUUID().toString();
        checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS);

        postCheckout(alice, key, hold.holdId(), PaymentSimulation.FAILURE)
                .expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:idempotency-key-reused");
    }

    @Test
    void keysAreScopedPerUser() {
        ShowSeatingInfo show = catalog.newShow();
        String key = "shared-key-" + UUID.randomUUID();
        HoldResponse alicesHold = hold(alice, show.showId(), "B3");
        HoldResponse bobsHold = hold(bob, show.showId(), "B4");

        BookingResponse alices = postCheckout(alice, key, alicesHold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isCreated().expectBody(BookingResponse.class).returnResult().getResponseBody();
        BookingResponse bobs = postCheckout(bob, key, bobsHold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isCreated().expectBody(BookingResponse.class).returnResult().getResponseBody();

        assertThat(bobs.bookingId()).isNotEqualTo(alices.bookingId());
    }

    @Test
    void aMissingOrMalformedKeyIsA400() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B5");

        postCheckout(alice, null, hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:missing-idempotency-key");
        postCheckout(alice, "has spaces", hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:missing-idempotency-key");
        postCheckout(alice, "x".repeat(101), hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isBadRequest();
        // Nothing happened: the hold is still active and can be checked out
        assertThat(holdStatus(hold.holdId())).isEqualTo("ACTIVE");
        assertThat(bookingOfHold(hold.holdId())).isNull();
    }

    @Test
    void aMissingHoldIdIsAValidationError() {
        client.post().uri("/api/v1/bookings")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.holdId").exists();
    }

    @Test
    void aSecondRequestWhileTheFirstIsPayingIsToldToWaitThenGetsTheResult() throws Exception {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2", "A3");
        String key = UUID.randomUUID().toString();
        CountDownLatch paying = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        payments.beforeCharge(request -> {
            paying.countDown();
            await(release);
        });

        CompletableFuture<EntityExchangeResult<byte[]>> first = CompletableFuture.supplyAsync(() ->
                checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS));
        assertThat(paying.await(10, TimeUnit.SECONDS)).isTrue();

        // Same key: in progress. Another key for the same hold: in progress too (one booking per hold)
        postCheckout(alice, key, hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:checkout-in-progress");
        postCheckout(alice, UUID.randomUUID().toString(), hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:checkout-in-progress");

        release.countDown();
        EntityExchangeResult<byte[]> done = first.get(10, TimeUnit.SECONDS);
        assertThat(done.getStatus().value()).isEqualTo(201);

        // The retry with the same key now gets the result; a new key gets "already checked out"
        assertThat(checkoutRaw(alice, key, hold.holdId(), PaymentSimulation.SUCCESS).getResponseBody())
                .isEqualTo(done.getResponseBody());
        postCheckout(alice, UUID.randomUUID().toString(), hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:hold-converted");
    }

    @Test
    void onlyTheOwnerCanCheckOutAnActiveHold() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1");

        postCheckout(bob, UUID.randomUUID().toString(), hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isForbidden();
        postCheckout(alice, UUID.randomUUID().toString(), UUID.randomUUID(), PaymentSimulation.SUCCESS)
                .expectStatus().isNotFound();

        client.delete().uri("/api/v1/shows/{showId}/holds/{holdId}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange().expectStatus().isNoContent();
        postCheckout(alice, UUID.randomUUID().toString(), hold.holdId(), PaymentSimulation.SUCCESS)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:hold-not-active");
        assertThat(bookingOfHold(hold.holdId())).isNull();
    }

    @Test
    void aConfirmedHoldCannotBeReleased() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A2");
        checkout(alice, hold.holdId());

        client.delete().uri("/api/v1/shows/{showId}/holds/{holdId}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:hold-converted");
        assertThat(seatRow(show.showId(), "A2").status()).isEqualTo("BOOKED");
    }

    @Test
    void bookingsCanBeReadByTheirOwnerAndAnAdminOnly() {
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse booking = checkout(alice, hold(alice, show.showId(), "B1").holdId());

        client.get().uri("/api/v1/bookings/{id}", booking.bookingId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.ticketCode").isEqualTo(booking.ticketCode())
                .jsonPath("$.status").isEqualTo("CONFIRMED");
        client.get().uri("/api/v1/bookings/{id}", booking.bookingId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(bob)))
                .exchange()
                .expectStatus().isForbidden();
        client.get().uri("/api/v1/bookings/{id}", booking.bookingId())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isOk();
        client.get().uri("/api/v1/bookings/{id}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange()
                .expectStatus().isNotFound();
        client.get().uri("/api/v1/bookings/{id}", booking.bookingId())
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void myBookingsArePagedNewestFirst() {
        UUID carol = UUID.randomUUID();
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse older = checkout(carol, hold(carol, show.showId(), "A1").holdId());
        ShowSeatingInfo other = catalog.newShow();
        BookingResponse newer = checkout(carol, hold(carol, other.showId(), "B1").holdId());
        checkout(bob, hold(bob, show.showId(), "A2").holdId());

        client.get().uri("/api/v1/bookings/me?size=1")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(carol)))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.totalElements").isEqualTo(2)
                .jsonPath("$.totalPages").isEqualTo(2)
                .jsonPath("$.content[0].bookingId").isEqualTo(newer.bookingId().toString());
        client.get().uri("/api/v1/bookings/me?page=1&size=1")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(carol)))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content[0].bookingId").isEqualTo(older.bookingId().toString());
        client.get().uri("/api/v1/bookings/me?size=51")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(carol)))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void theCorrelationIdTravelsIntoTheOutboxEvent() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B2");

        EntityExchangeResult<BookingResponse> result = client.post().uri("/api/v1/bookings")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header(CorrelationIds.HEADER, "smoke-123")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new com.seatlock.booking.api.dto.CheckoutRequest(hold.holdId(), null))
                .exchange()
                .expectStatus().isCreated()
                .expectHeader().valueEquals(CorrelationIds.HEADER, "smoke-123")
                .expectBody(BookingResponse.class).returnResult();

        assertThat(jdbc.sql("SELECT correlation_id FROM outbox_events WHERE aggregate_id = ?")
                .param(result.getResponseBody().bookingId()).query(String.class).single()).isEqualTo("smoke-123");
    }

    @Test
    void bookingMetricsArePublished() {
        client.get().uri("/actuator/prometheus")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(text -> assertThat(text)
                        .contains("seatlock_bookings_total{application=\"booking-service\",status=\"confirmed\"}")
                        .contains("seatlock_bookings_total{application=\"booking-service\",status=\"failed\"}")
                        .contains("seatlock_bookings_total{application=\"booking-service\",status=\"cancelled\"}")
                        .contains("seatlock_refunds_pending")
                        .contains("seatlock_checkout_duration_seconds_count")
                        // Buckets (seatlock-metrics.yml) for the checkout p95 panel and the CheckoutSlow alert; present
                        // from startup like the counter, so the panel never shows "no data"
                        .containsPattern("seatlock_checkout_duration_seconds_bucket\\{(?=[^}]*outcome=\"confirmed\")"
                                + "(?=[^}]*le=\"2.5\")[^}]*}"));
    }

    static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the test to release the payment");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
