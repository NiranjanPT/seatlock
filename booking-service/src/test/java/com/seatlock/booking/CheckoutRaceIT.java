package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.ShowSnapshot;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.booking.service.CheckoutSteps;
import com.seatlock.booking.service.HoldCloser;
import com.seatlock.booking.service.HoldSweeper;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checkout racing the end of its hold: the sweeper expiring it or the user releasing it while payment is in flight.
 * The hold's {@code @Version} lets exactly one side win, and the loser leaves no trace. Shares {@link HoldExpiryIT}'s
 * context (2-second holds, sweeper switched off so the test decides when it runs).
 */
@TestPropertySource(properties = {
        "seatlock.booking.hold-ttl=2s",
        "seatlock.booking.sweeper.enabled=false"})
class CheckoutRaceIT extends AbstractIntegrationTest {

    @Autowired
    HoldSweeper sweeper;

    @Autowired
    HoldCloser closer;

    @Autowired
    CheckoutSteps steps;

    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID alice = UUID.randomUUID();

    private static void awaitExpiry(Instant expiresAt) {
        await().atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(50))
                .until(() -> Instant.now().isAfter(expiresAt));
    }

    private Map<String, Object> checkoutProblem(UUID holdId, int expectedStatus) {
        EntityExchangeResult<byte[]> result = postCheckout(alice, UUID.randomUUID().toString(), holdId,
                PaymentSimulation.SUCCESS).expectStatus().isEqualTo(expectedStatus).expectBody().returnResult();
        return json.readValue(result.getResponseBody(), Map.class);
    }

    @Test
    void theSweeperExpiringTheHoldDuringPaymentWinsAndThePaymentIsRefunded() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");
        payments.beforeCharge(request -> {
            awaitExpiry(hold.expiresAt());
            assertThat(sweeper.sweepExpiredHolds()).isGreaterThanOrEqualTo(1);
        });

        Map<String, Object> problem = checkoutProblem(hold.holdId(), 409);

        assertThat(problem).containsEntry("type", "urn:seatlock:problem:hold-lost")
                .containsEntry("failureReason", "HOLD_LOST");
        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));
        assertThat(bookingStatus(bookingId)).isEqualTo("FAILED");
        assertThat(holdStatus(hold.holdId())).isEqualTo("EXPIRED");
        assertThat(seatRow(show.showId(), "A1").status()).isEqualTo("AVAILABLE");
        assertThat(seatRow(show.showId(), "A2").status()).isEqualTo("AVAILABLE");
        // The charge was approved, so it was refunded, and that is recorded
        assertThat(payments.refunded(bookingId)).isTrue();
        assertThat(refundStatus(bookingId)).isEqualTo("REFUNDED");
        assertThat(outboxTopics(bookingId)).containsExactly("booking.failed");
    }

    @Test
    void theUserReleasingTheHoldDuringPaymentWinsToo() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B1");
        payments.beforeCharge(request -> client.delete()
                .uri("/api/v1/shows/{showId}/holds/{holdId}", show.showId(), hold.holdId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .exchange().expectStatus().isNoContent());

        Map<String, Object> problem = checkoutProblem(hold.holdId(), 409);

        assertThat(problem).containsEntry("failureReason", "HOLD_LOST");
        UUID bookingId = UUID.fromString((String) problem.get("bookingId"));
        assertThat(holdStatus(hold.holdId())).isEqualTo("RELEASED");
        assertThat(seatRow(show.showId(), "B1").status()).isEqualTo("AVAILABLE");
        assertThat(refundStatus(bookingId)).isEqualTo("REFUNDED");
    }

    @Test
    void anExpiredHoldCannotBeCheckedOut() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "B2");
        awaitExpiry(hold.expiresAt());

        Map<String, Object> problem = checkoutProblem(hold.holdId(), 409);

        assertThat(problem).containsEntry("type", "urn:seatlock:problem:hold-expired");
        assertThat(bookingOfHold(hold.holdId())).isNull();
    }

    /**
     * Confirm and expire fired at the same instant on the same hold, ten times over: in every pair exactly one wins,
     * and the hold, its seats and the booking always tell the same story.
     */
    @Test
    void confirmAndExpireRacingOnTheSameHoldNeverBothWin() throws Exception {
        record Pair(UUID bookingId, UUID holdId, UUID showId) {
        }
        List<Pair> pairs = new ArrayList<>();
        Instant latestExpiry = Instant.EPOCH;
        for (int i = 0; i < 10; i++) {
            ShowSeatingInfo show = catalog.newShow();
            UUID user = UUID.randomUUID();
            HoldResponse hold = hold(user, show.showId(), "A1", "B1");
            Booking booking = steps.begin(new CheckoutSteps.BeginCommand(user, "race@example.com", "Racer",
                    UUID.randomUUID().toString(), "0".repeat(64), hold.holdId(), ShowSnapshot.of(show)));
            pairs.add(new Pair(booking.getId(), hold.holdId(), show.showId()));
            latestExpiry = hold.expiresAt();
        }
        awaitExpiry(latestExpiry);

        int confirmedCount = 0;
        int expiredCount = 0;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < pairs.size(); i++) {
                Pair pair = pairs.get(i);
                // Confirm does more work before its first write than expire; giving expire a small head start or
                // delay in turns makes both outcomes occur, so both branches below are exercised
                long expireDelayMillis = i % 2 == 0 ? 0 : 15;
                CountDownLatch start = new CountDownLatch(1);
                Future<Boolean> confirm = pool.submit(() -> {
                    start.await();
                    try {
                        steps.confirm(pair.bookingId(), "ref-" + pair.bookingId());
                        return true;
                    } catch (RuntimeException lost) {
                        return false;
                    }
                });
                Future<Boolean> expire = pool.submit(() -> {
                    start.await();
                    Thread.sleep(expireDelayMillis);
                    return closer.expire(pair.holdId());
                });
                start.countDown();
                boolean confirmed = confirm.get();
                boolean expired = expire.get();

                assertThat(confirmed ^ expired).as("exactly one of confirm/expire won for %s", pair).isTrue();
                String seatA = seatRow(pair.showId(), "A1").status();
                String seatB = seatRow(pair.showId(), "B1").status();
                if (confirmed) {
                    confirmedCount++;
                    assertThat(holdStatus(pair.holdId())).isEqualTo("CONVERTED");
                    assertThat(bookingStatus(pair.bookingId())).isEqualTo("CONFIRMED");
                    assertThat(List.of(seatA, seatB)).containsOnly("BOOKED");
                } else {
                    expiredCount++;
                    assertThat(holdStatus(pair.holdId())).isEqualTo("EXPIRED");
                    assertThat(bookingStatus(pair.bookingId())).isEqualTo("PENDING_PAYMENT");
                    assertThat(List.of(seatA, seatB)).containsOnly("AVAILABLE");
                    // What the saga does next: compensate (no seats left to free)
                    assertThat(steps.compensate(pair.bookingId(),
                            com.seatlock.booking.domain.FailureReason.HOLD_LOST, true)).isTrue();
                }
            }
        }
        System.out.printf("confirm vs expire: %d confirmed, %d expired%n", confirmedCount, expiredCount);
    }
}
