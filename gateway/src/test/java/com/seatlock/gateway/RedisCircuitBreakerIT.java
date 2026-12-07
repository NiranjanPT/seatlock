package com.seatlock.gateway;

import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestTokens;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis hangs (container paused: connections stay open, nothing answers, like a network partition) → the first
 * requests pay the 500 ms Redis timeout and are allowed (fail open), the breaker opens, and every following request is
 * fast again and still allowed: the rate limiter is skipped. When Redis is back, a trial call closes the breaker and
 * the limits are enforced again.
 *
 * <p>Its own application context (the properties below differ from the other tests), so it also gets its own Redis
 * container: pausing it cannot slow down any other test class.
 */
@TestPropertySource(properties = {
        "seatlock.redis.circuit-breaker.sliding-window-size=4",
        "seatlock.redis.circuit-breaker.minimum-number-of-calls=2",
        "seatlock.redis.circuit-breaker.wait-in-open-state=2s",
        "seatlock.redis.circuit-breaker.permitted-calls-in-half-open-state=1"})
class RedisCircuitBreakerIT extends AbstractGatewayIT {

    private static final String REMAINING = "X-RateLimit-Remaining";

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    CircuitBreaker redisCircuitBreaker;

    private boolean paused;

    @AfterEach
    void neverLeaveRedisPaused() {
        if (paused) {
            unpauseRedis();
        }
    }

    @Test
    void whileRedisHangsRequestsAreFastAndAllowedThenRateLimitingResumes() {
        assertThat(browse().getResponseHeaders().getFirst(REMAINING)).as("rate limited while Redis is up").isNotNull();
        assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        pauseRedis();

        // First requests: the token-bucket script times out (500 ms) and the request is allowed anyway (fail open).
        // With the success before the pause, one or two failures open the breaker (minimum 2 calls, 50 %).
        int slowRequests = 0;
        while (redisCircuitBreaker.getState() == CircuitBreaker.State.CLOSED) {
            assertThat(slowRequests).as("breaker opened after a few failures").isLessThan(4);
            long start = System.nanoTime();
            EntityExchangeResult<Void> result = browse();
            assertThat(millisSince(start)).as("request pays the Redis timeout").isGreaterThanOrEqualTo(400);
            assertThat(result.getResponseHeaders().getFirst(REMAINING)).as("no limit headers when failing open")
                    .isNull();
            slowRequests++;
        }
        assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // Breaker open: Redis is not even called. Six logins from one IP (the auth bucket allows 3) are all allowed,
        // all fast, and all reach auth-service.
        for (int i = 0; i < 6; i++) {
            long start = System.nanoTime();
            assertThat(login()).isEqualTo(200);
            assertThat(millisSince(start)).as("login %d with the breaker open", i).isLessThan(500);
        }
        assertThat(BackendStubs.requests(AUTH)).hasSize(6);

        String metrics = client.get().uri("/actuator/prometheus").exchange()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(metrics)
                .containsPattern("resilience4j_circuitbreaker_state\\{[^}]*name=\"redis\"[^}]*state=\"open\"[^}]*} 1.0")
                .containsPattern("resilience4j_circuitbreaker_not_permitted_calls_total\\{[^}]*name=\"redis\"")
                // The six logins above went through with no limit at all: counted, so RateLimiterFailOpen can alert
                .containsPattern("seatlock_gateway_rate_limit_total\\{(?=[^}]*outcome=\"fail_open\")"
                        + "(?=[^}]*policy=\"auth\")[^}]*} (?:[6-9]|[1-9][0-9]+)\\.0");

        unpauseRedis();

        // After wait-in-open-state the breaker lets a trial call through; it succeeds and the breaker closes. Each poll
        // is a new user (own bucket), so the polling itself is never rate limited.
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            browse();
            assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        });

        // Rate limiting is back: limit headers again, and hammering login is refused again
        assertThat(browse().getResponseHeaders().getFirst(REMAINING)).isNotNull();
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            statuses.add(login());
        }
        assertThat(statuses).as("auth bucket enforced again").contains(429);
    }

    /** A GET as a new user (so a fresh default bucket), through the rate limiter to the catalog stub. */
    private EntityExchangeResult<Void> browse() {
        return client.get().uri("/api/v1/movies")
                .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(TestTokens.user(UUID.randomUUID())))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Void.class).returnResult();
    }

    private int login() {
        return client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"email\":\"a@b.c\",\"password\":\"x\"}")
                .exchange()
                .returnResult(Void.class).getStatus().value();
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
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
