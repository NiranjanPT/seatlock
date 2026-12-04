package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.catalog.api.dto.MovieResponse;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;

/**
 * Redis hangs (container paused: connections stay open, nothing answers, like a network partition) → the first read
 * pays the 2 s Redis timeouts, the breaker opens, and every following read is fast again, straight from PostgreSQL. An
 * admin write meanwhile succeeds although its eviction cannot run. When Redis is back, the breaker closes, the cache
 * whose eviction was skipped is cleared (no stale read, ever), and caching resumes.
 *
 * <p>Its own application context (the properties below differ from the other tests), so it also gets its own
 * containers: pausing Redis cannot slow down any other test class.
 */
@TestPropertySource(properties = {
        "seatlock.redis.circuit-breaker.sliding-window-size=4",
        "seatlock.redis.circuit-breaker.minimum-number-of-calls=2",
        "seatlock.redis.circuit-breaker.wait-in-open-state=2s",
        "seatlock.redis.circuit-breaker.permitted-calls-in-half-open-state=1"})
class RedisCacheCircuitBreakerIT extends AbstractIntegrationTest {

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    CircuitBreaker redisCircuitBreaker;

    @Autowired
    StringRedisTemplate redis;

    private boolean paused;

    @AfterEach
    void neverLeaveRedisPaused() {
        if (paused) {
            unpauseRedis();
        }
    }

    @Test
    void whileRedisHangsReadsComeFastFromTheDatabaseAndNoStaleEntrySurvivesTheOutage() {
        MovieResponse movie = createMovie();
        String key = "catalog::movie:v1::" + movie.id();
        getTitle(movie.id());
        assertThat(redis.hasKey(key)).as("cached while Redis is up").isTrue();
        assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);

        pauseRedis();

        // First read(s): the cache get times out (2 s), PostgreSQL answers, the put times out too. The breaker opens.
        int slowReads = 0;
        while (redisCircuitBreaker.getState() == CircuitBreaker.State.CLOSED) {
            assertThat(slowReads).as("breaker opened after a few failures").isLessThan(4);
            long start = System.nanoTime();
            assertThat(getTitle(movie.id())).isEqualTo(movie.title());
            assertThat(millisSince(start)).as("read pays the Redis timeout").isGreaterThanOrEqualTo(1_500);
            slowReads++;
        }
        assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // Breaker open: Redis is not even called, reads are fast and correct
        for (int i = 0; i < 3; i++) {
            long start = System.nanoTime();
            assertThat(getTitle(movie.id())).isEqualTo(movie.title());
            assertThat(millisSince(start)).as("read %d with the breaker open", i).isLessThan(500);
        }

        // An admin write still succeeds, fast, although its after-commit eviction cannot reach Redis
        long start = System.nanoTime();
        client.put().uri("/api/v1/movies/{id}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Renamed during the outage", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isOk();
        assertThat(millisSince(start)).as("admin write with the breaker open").isLessThan(500);
        assertThat(getTitle(movie.id())).isEqualTo("Renamed during the outage");

        String metrics = client.get().uri("/actuator/prometheus").exchange()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(metrics)
                .containsPattern("resilience4j_circuitbreaker_state\\{[^}]*name=\"redis\"[^}]*state=\"open\"[^}]*} 1.0")
                .containsPattern("resilience4j_circuitbreaker_not_permitted_calls_total\\{[^}]*name=\"redis\"");

        unpauseRedis();

        // Redis still holds the pre-outage entry (old title). Every read during recovery must show the new title: the
        // first permitted Redis call clears the stale cache before it reads.
        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
            assertThat(getTitle(movie.id())).as("never the stale entry").isEqualTo("Renamed during the outage");
            assertThat(redisCircuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        });

        // Caching resumed: the next read stores the current value in Redis again
        getTitle(movie.id());
        assertThat(redis.opsForValue().get(key)).contains("Renamed during the outage");
    }

    private String getTitle(UUID id) {
        return client.get().uri("/api/v1/movies/{id}", id)
                .exchange()
                .expectStatus().isOk()
                .expectBody(MovieResponse.class).returnResult().getResponseBody().title();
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
