package com.seatlock.catalog.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.cache.RedisCacheWriter;

/** {@link CircuitBreakingRedisCacheWriter} with a stand-in Redis writer and the real breaker configuration. */
class CircuitBreakingRedisCacheWriterTest {

    private static final byte[] KEY = bytes("catalog::movie:v1::42");
    private static final byte[] VALUE = bytes("{\"title\":\"Dune\"}");
    private static final Duration TTL = Duration.ofMinutes(30);

    private final RedisCacheWriter redis = mock(RedisCacheWriter.class);
    private final CircuitBreaker breaker = newBreaker();
    private final CircuitBreakingRedisCacheWriter writer =
            new CircuitBreakingRedisCacheWriter(redis, breaker, CacheConfig::keyPrefix);

    @Test
    void whileRedisIsUpCallsPassThrough() {
        when(redis.get("movie:v1", KEY, TTL)).thenReturn(VALUE);

        assertThat(writer.get("movie:v1", KEY, TTL)).isEqualTo(VALUE);
        writer.put("movie:v1", KEY, VALUE, TTL);

        verify(redis).put("movie:v1", KEY, VALUE, TTL);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void aRedisFailureIsACacheMissAndIsRecordedByTheBreaker() {
        when(redis.get("movie:v1", KEY, TTL)).thenThrow(new QueryTimeoutException("Redis command timed out"));

        assertThat(writer.get("movie:v1", KEY, TTL)).as("miss: the caller reads the database").isNull();
        assertThat(writer.get("movie:v1", KEY, TTL)).isNull();

        assertThat(breaker.getState()).as("2 failures of 2 calls").isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void whileOpenRedisIsNotCalledAtAll() {
        breaker.transitionToOpenState();

        assertThat(writer.get("movie:v1", KEY, TTL)).isNull();
        writer.put("movie:v1", KEY, VALUE, TTL);
        assertThat(writer.putIfAbsent("movie:v1", KEY, VALUE, TTL)).isNull();

        verifyNoInteractions(redis);
    }

    @Test
    void syncGetWithoutRedisLoadsFromTheDatabase() {
        breaker.transitionToOpenState();

        assertThat(writer.get("movie:v1", KEY, () -> VALUE, TTL, false)).isEqualTo(VALUE);
        verifyNoInteractions(redis);
    }

    @Test
    void skippedEvictionsAreClearedByTheFirstCallAfterRedisIsBack() {
        breaker.transitionToOpenState();
        writer.evict("movie:v1", KEY);
        writer.clear("movies:v1", bytes("catalog::movies:v1::*"));
        assertThat(writer.staleCaches()).containsExactlyInAnyOrder("movie:v1", "movies:v1");
        verifyNoInteractions(redis);

        breaker.transitionToClosedState();
        writer.get("show:v1", KEY, TTL);

        // Both stale caches are cleared completely, and before the read itself
        InOrder order = inOrder(redis);
        order.verify(redis).clear(eq("movie:v1"), aryEq(bytes("catalog::movie:v1::*")));
        order.verify(redis).get("show:v1", KEY, TTL);
        verify(redis).clear(eq("movies:v1"), aryEq(bytes("catalog::movies:v1::*")));
        assertThat(writer.staleCaches()).isEmpty();
    }

    @Test
    void aFailedEvictionWhileClosedAlsoMarksTheCacheStale() {
        doThrow(new QueryTimeoutException("Redis command timed out")).when(redis).evict("movie:v1", KEY);

        writer.evict("movie:v1", KEY); // no exception: the admin write that triggered it still succeeds

        assertThat(writer.staleCaches()).containsExactly("movie:v1");
    }

    @Test
    void ifClearingAStaleCacheFailsItStaysStaleAndTheCallFallsBack() {
        breaker.transitionToOpenState();
        writer.evict("movie:v1", KEY);
        breaker.transitionToClosedState();
        doThrow(new QueryTimeoutException("Redis command timed out")).when(redis).clear(eq("movie:v1"), any());

        assertThat(writer.get("movie:v1", KEY, TTL)).isNull();

        verify(redis, never()).get(any(), any(), any(Duration.class));
        assertThat(writer.staleCaches()).containsExactly("movie:v1");
    }

    @Test
    void otherExceptionsAreBugsAndPropagate() {
        when(redis.get("movie:v1", KEY, TTL)).thenThrow(new IllegalStateException("a bug, not an outage"));

        assertThatThrownBy(() -> writer.get("movie:v1", KEY, TTL)).isInstanceOf(IllegalStateException.class);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void theStatisticsCollectorVariantSharesTheBreakerAndTheStaleList() {
        RedisCacheWriter withStats = mock(RedisCacheWriter.class);
        when(redis.withStatisticsCollector(any())).thenReturn(withStats);
        RedisCacheWriter collecting = writer.withStatisticsCollector(null);

        breaker.transitionToOpenState();
        collecting.evict("movie:v1", KEY);

        assertThat(writer.staleCaches()).containsExactly("movie:v1");
        verifyNoInteractions(withStats);
    }

    private static CircuitBreaker newBreaker() {
        RedisCircuitBreakerConfig config = new RedisCircuitBreakerConfig();
        return config.redisCircuitBreaker(config.circuitBreakerRegistry(new SimpleMeterRegistry()),
                new RedisCircuitBreakerProperties(4, 2, 50, Duration.ofSeconds(1), 50, Duration.ofSeconds(30), 1));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
