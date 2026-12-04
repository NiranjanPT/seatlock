package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.client.RestTestClient;
import tools.jackson.databind.json.JsonMapper;

/** Cancelling a confirmed booking: seats back on sale, refund, event; and the rules around it. */
class CancelBookingIT extends AbstractIntegrationTest {

    private final StompTestClient stomp = new StompTestClient();
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @AfterEach
    void closeStomp() {
        stomp.close();
    }

    private RestTestClient.ResponseSpec cancel(String token, UUID bookingId) {
        return client.post().uri("/api/v1/bookings/{id}/cancel", bookingId)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .exchange();
    }

    @Test
    void theOwnerCancelsTheSeatsGoBackOnSaleAndTheMoneyIsRefunded() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse booking = checkout(alice, hold(alice, show.showId(), "A1", "A2").holdId());
        StompTestClient.Connection watcher = stomp.connect(port, tokenFor(UUID.randomUUID()));
        BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(show.showId()));

        BookingResponse cancelled = cancel(tokenFor(alice), booking.bookingId())
                .expectStatus().isOk()
                .expectBody(BookingResponse.class).returnResult().getResponseBody();

        assertThat(cancelled.status().name()).isEqualTo("CANCELLED");
        assertThat(cancelled.cancelledAt()).isNotNull();
        assertThat(cancelled.ticketCode()).isEqualTo(booking.ticketCode());
        assertThat(cancelled.refundStatus().name()).isEqualTo("REFUNDED");
        assertThat(payments.refunded(booking.bookingId())).isTrue();
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(seatRow(show.showId(), "A2")).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(outboxTopics(booking.bookingId())).containsExactly("booking.confirmed", "booking.cancelled");
        Map<String, Object> released = SeatUpdatesIT.next(updates);
        assertThat(released).containsEntry("status", "RELEASED").containsEntry("seatIds", List.of("A1", "A2"));

        // Someone else can buy them now
        assertThat(checkout(bob, hold(bob, show.showId(), "A1").holdId()).status().name()).isEqualTo("CONFIRMED");
        watcher.close();
    }

    @Test
    void cancellingTwiceIsHarmless() {
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse booking = checkout(alice, hold(alice, show.showId(), "B1").holdId());

        cancel(tokenFor(alice), booking.bookingId()).expectStatus().isOk();
        cancel(tokenFor(alice), booking.bookingId()).expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("CANCELLED");

        assertThat(outboxTopics(booking.bookingId())).containsExactly("booking.confirmed", "booking.cancelled");
        assertThat(payments.refundCalls(booking.bookingId())).isEqualTo(1);
    }

    @Test
    void twoConcurrentCancelsProduceOneCancellation() throws Exception {
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse booking = checkout(alice, hold(alice, show.showId(), "B2").holdId());
        String token = tokenFor(alice);

        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() ->
                cancel(token, booking.bookingId()).returnResult().getStatus().value());
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(() ->
                cancel(token, booking.bookingId()).returnResult().getStatus().value());

        assertThat(List.of(first.get(), second.get())).containsOnly(200);
        assertThat(outboxTopics(booking.bookingId())).containsExactly("booking.confirmed", "booking.cancelled");
    }

    @Test
    void onlyTheOwnerMayCancel() {
        ShowSeatingInfo show = catalog.newShow();
        BookingResponse booking = checkout(alice, hold(alice, show.showId(), "B3").holdId());

        cancel(tokenFor(bob), booking.bookingId()).expectStatus().isForbidden();
        cancel(adminToken(), booking.bookingId()).expectStatus().isForbidden();
        cancel(tokenFor(alice), UUID.randomUUID()).expectStatus().isNotFound();
        assertThat(bookingStatus(booking.bookingId())).isEqualTo("CONFIRMED");
    }

    @Test
    void aFailedCheckoutCannotBeCancelled() {
        ShowSeatingInfo show = catalog.newShow();
        UUID holdId = hold(alice, show.showId(), "B4").holdId();
        byte[] body = postCheckout(alice, UUID.randomUUID().toString(), holdId, PaymentSimulation.FAILURE)
                .expectStatus().isEqualTo(402).expectBody().returnResult().getResponseBody();
        UUID bookingId = UUID.fromString((String) JsonMapper.builder().build().readValue(body, Map.class)
                .get("bookingId"));

        cancel(tokenFor(alice), bookingId)
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:booking-not-cancellable");
    }

    @Test
    void cancellationClosesTwoHoursBeforeTheShow() {
        ShowSeatingInfo soon = catalog.newShow(Instant.now().plus(90, ChronoUnit.MINUTES));
        BookingResponse booking = checkout(alice, hold(alice, soon.showId(), "A5").holdId());

        cancel(tokenFor(alice), booking.bookingId())
                .expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:cancellation-closed");
        assertThat(bookingStatus(booking.bookingId())).isEqualTo("CONFIRMED");
        assertThat(seatRow(soon.showId(), "A5").status()).isEqualTo("BOOKED");
    }
}
