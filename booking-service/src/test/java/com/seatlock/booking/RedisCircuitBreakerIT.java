package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.RedisGuard;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis hangs (container paused: connections stay open, nothing answers, like a network partition) → the first hold
 * pays the 2 s timeouts, the breaker opens, and every following hold is fast again: Redis is skipped and the database
 * guard alone holds the seats. When Redis is back, trial calls close the breaker and locks are taken in Redis again.
 *
 * <p>Its own application context (the properties below differ from the other tests), so it also gets its own Redis
 * container: pausing it cannot slow down any other test class.
 */
@TestPropertySource(properties = {
        "seatlock.redis.circuit-breaker.sliding-window-size=4",
        "seatlock.redis.circuit-breaker.minimum-number-of-calls=2",
        "seatlock.redis.circuit-breaker.wait-in-open-state=2s",
        "seatlock.redis.circuit-breaker.permitted-calls-in-half-open-state=1",
        // Keep the sweeper out of it: its Redis releases would also count as calls
        "seatlock.booking.sweeper.enabled=false"})
class RedisCircuitBreakerIT extends AbstractIntegrationTest {

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    RedisGuard guard;

    private boolean paused;

    @AfterEach
    void neverLeaveRedisPaused() {
        if (paused) {
            unpauseRedis();
        }
    }

    @Test
    void whileRedisHangsHoldsStayFastAndUseTheDatabaseGuardThenRedisIsUsedAgain() {
        ShowSeatingInfo show = catalog.newShow();
        UUID showId = show.showId();
        assertThat(guard.state()).isEqualTo(CircuitBreaker.State.CLOSED);

        pauseRedis();

        // First hold: the lock script times out (2 s), the seats are held by the database guard alone (201), and the
        // after-commit live-update publish times out too. Two failures: the breaker opens.
        long first = timedHold(showId, "A1");
        assertThat(first).as("first hold pays the Redis timeouts").isGreaterThanOrEqualTo(1_500);
        assertThat(guard.state()).isEqualTo(CircuitBreaker.State.OPEN);

        // Breaker open: Redis is not even called, so holds are fast again, and still correct (201, seats held)
        for (String seat : new String[] {"A2", "A3", "A4"}) {
            assertThat(timedHold(showId, seat)).as("hold of %s with the breaker open", seat).isLessThan(500);
        }
        client.get().uri("/actuator/health/readiness").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
        String metrics = client.get().uri("/actuator/prometheus").exchange()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(metrics)
                .containsPattern("resilience4j_circuitbreaker_state\\{[^}]*name=\"redis\"[^}]*state=\"open\"[^}]*} 1.0")
                .containsPattern("resilience4j_circuitbreaker_not_permitted_calls_total\\{[^}]*name=\"redis\"");

        unpauseRedis();

        // After wait-in-open-state the breaker lets a trial call through; it succeeds and the breaker closes
        AtomicInteger nextSeat = new AtomicInteger(1);
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            hold(UUID.randomUUID(), showId, "B" + nextSeat.getAndIncrement());
            assertThat(guard.state()).isEqualTo(CircuitBreaker.State.CLOSED);
        });
        HoldResponse back = hold(UUID.randomUUID(), showId, "A5");
        assertThat(locks.holderOf(showId, "A5")).as("Redis lock taken again").isEqualTo(back.holdId().toString());
    }

    /** Holds one seat for a new user, expects 201, returns how long the request took in ms. */
    private long timedHold(UUID showId, String seat) {
        long start = System.nanoTime();
        hold(UUID.randomUUID(), showId, seat);
        return (System.nanoTime() - start) / 1_000_000;
    }

    private void pauseRedis() {
        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = true;
    }

    private void unpauseRedis() {
        redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = false;
    }
}
