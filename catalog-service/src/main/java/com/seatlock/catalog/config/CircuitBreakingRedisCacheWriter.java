package com.seatlock.catalog.config;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.cache.CacheStatistics;
import org.springframework.data.redis.cache.CacheStatisticsCollector;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnection;

/**
 * The catalog cache's Redis I/O, run through the {@code redis} circuit breaker ({@link RedisCircuitBreakerConfig}).
 * When Redis fails or the breaker is open, the cache is simply skipped: a read is a miss (so PostgreSQL answers), a write
 * is dropped. Requests never fail and, once the breaker is open, never wait for Redis.
 *
 * <p><b>Why at the writer, not around the {@code Cache}:</b> the cache manager is transaction-aware, so evictions run
 * after the database commit, inside a transaction callback that a {@code CacheErrorHandler} or a {@code Cache}
 * decorator never sees. Every Redis command of every cache passes through this writer, those evictions included.
 *
 * <p><b>Skipped evictions must not leave stale data.</b> An admin write while Redis is unavailable cannot delete the
 * cached entries it changed; once Redis is back they would be served again until their TTL ran out. So the name of
 * every cache whose eviction was skipped is remembered, and the first Redis call permitted afterwards (the trial call
 * that closes the breaker, or the next call if the breaker never opened) first clears those caches completely, then
 * runs. Clearing whole caches (SCAN + DEL, as {@code allEntries} evictions already do) is simpler than tracking keys
 * and costs one refill. What is left: if this replica stops before Redis comes back, the list is lost and the entries
 * expire with their TTL (2-30 min, {@code seatlock.cache.ttl}).
 *
 * <p><b>The delegate must write synchronously</b> ({@code immediateWrites()} in {@link CacheConfig}). With Lettuce,
 * Spring Data Redis otherwise sends puts, evictions and clears fire-and-forget: they return before Redis answered, so
 * a failed eviction would never be seen (and never marked stale), and the clear after an outage could still be in
 * flight when the read behind it runs, serving the stale entry once. The manual P7.1 check caught exactly that.
 *
 * <p>Only Redis outages ({@link DataAccessException}, and {@link CallNotPermittedException} while open) are absorbed;
 * anything else is a bug and propagates. Each real failure is logged at WARN (a few, until the breaker opens); skipped
 * calls are not logged but counted ({@code resilience4j_circuitbreaker_not_permitted_calls_total}).
 */
public class CircuitBreakingRedisCacheWriter implements RedisCacheWriter {

    private static final Logger log = LoggerFactory.getLogger(CircuitBreakingRedisCacheWriter.class);

    private final RedisCacheWriter delegate;
    private final CircuitBreaker breaker;
    private final Function<String, String> keyPrefix;
    private final Set<String> staleCaches;

    /**
     * @param delegate  the writer that talks to Redis
     * @param breaker   the {@code redis} circuit breaker
     * @param keyPrefix a cache's key prefix, e.g. {@code catalog::movie:v1::}, to clear a stale cache by pattern
     */
    public CircuitBreakingRedisCacheWriter(RedisCacheWriter delegate, CircuitBreaker breaker,
            Function<String, String> keyPrefix) {
        this(delegate, breaker, keyPrefix, ConcurrentHashMap.newKeySet());
    }

    private CircuitBreakingRedisCacheWriter(RedisCacheWriter delegate, CircuitBreaker breaker,
            Function<String, String> keyPrefix, Set<String> staleCaches) {
        this.delegate = delegate;
        this.breaker = breaker;
        this.keyPrefix = keyPrefix;
        this.staleCaches = staleCaches;
    }

    // ---------------------------------------------------------------- reads: Redis unavailable = cache miss

    @Override
    public byte[] get(String name, byte[] key) {
        return call("get", name, () -> delegate.get(name, key), () -> null);
    }

    @Override
    public byte[] get(String name, byte[] key, Duration ttl) {
        return call("get", name, () -> delegate.get(name, key, ttl), () -> null);
    }

    /** {@code @Cacheable(sync = true)}: without Redis, the value comes straight from the loader (the database). */
    @Override
    public byte[] get(String name, byte[] key, Supplier<byte[]> valueLoader, Duration ttl, boolean timeToIdleEnabled) {
        return call("get", name, () -> delegate.get(name, key, valueLoader, ttl, timeToIdleEnabled), valueLoader);
    }

    @Override
    public boolean supportsAsyncRetrieve() {
        return delegate.supportsAsyncRetrieve();
    }

    @Override
    public CompletableFuture<byte[]> retrieve(String name, byte[] key, Duration ttl) {
        return callAsync("get", name, () -> delegate.retrieve(name, key, ttl), () -> null);
    }

    // ---------------------------------------------------------------- writes: Redis unavailable = not cached

    @Override
    public void put(String name, byte[] key, byte[] value, Duration ttl) {
        call("put", name, () -> {
            delegate.put(name, key, value, ttl);
            return null;
        }, () -> null);
    }

    @Override
    public CompletableFuture<Void> store(String name, byte[] key, byte[] value, Duration ttl) {
        return callAsync("put", name, () -> delegate.store(name, key, value, ttl), () -> null);
    }

    @Override
    public byte[] putIfAbsent(String name, byte[] key, byte[] value, Duration ttl) {
        return call("put", name, () -> delegate.putIfAbsent(name, key, value, ttl), () -> null);
    }

    // ---------------------------------------------------------------- evictions: Redis unavailable = cache now stale

    @Override
    public void remove(String name, byte[] key) {
        evict(name, key);
    }

    @Override
    public void evict(String name, byte[] key) {
        call("evict", name, () -> {
            delegate.evict(name, key);
            return null;
        }, () -> markStale(name, null));
    }

    @Override
    public boolean evictIfPresent(String name, byte[] key) {
        return call("evict", name, () -> delegate.evictIfPresent(name, key), () -> markStale(name, false));
    }

    @Override
    public void clean(String name, byte[] pattern) {
        clear(name, pattern);
    }

    @Override
    public void clear(String name, byte[] pattern) {
        call("clear", name, () -> {
            delegate.clear(name, pattern);
            return null;
        }, () -> markStale(name, null));
    }

    @Override
    public boolean invalidate(String name, byte[] pattern) {
        return call("clear", name, () -> delegate.invalidate(name, pattern), () -> markStale(name, false));
    }

    // ---------------------------------------------------------------- the rest

    /** Not used by the cache itself; guarded like everything else, but there is no sensible fallback. */
    @Override
    public <T> T execute(Function<RedisConnection, T> callback) {
        return breaker.executeSupplier(() -> delegate.execute(callback));
    }

    @Override
    public CacheStatistics getCacheStatistics(String cacheName) {
        return delegate.getCacheStatistics(cacheName);
    }

    @Override
    public void clearStatistics(String name) {
        delegate.clearStatistics(name);
    }

    @Override
    public RedisCacheWriter withStatisticsCollector(CacheStatisticsCollector cacheStatisticsCollector) {
        return new CircuitBreakingRedisCacheWriter(delegate.withStatisticsCollector(cacheStatisticsCollector), breaker,
                keyPrefix, staleCaches);
    }

    /** Names of the caches whose evictions were skipped and that are not cleared yet (for tests and diagnostics). */
    public Set<String> staleCaches() {
        return Set.copyOf(staleCaches);
    }

    // ---------------------------------------------------------------- the guard

    private <T> T call(String operation, String name, Supplier<T> redisCall, Supplier<T> fallback) {
        try {
            return breaker.executeSupplier(() -> {
                clearStaleCaches();
                return redisCall.get();
            });
        } catch (CallNotPermittedException open) {
            return fallback.get();
        } catch (DataAccessException failed) {
            logFailure(operation, name, failed);
            return fallback.get();
        }
    }

    /** {@link #call} for the asynchronous variants: the outcome is recorded when the future completes. */
    private <T> CompletableFuture<T> callAsync(String operation, String name,
            Supplier<CompletableFuture<T>> redisCall, Supplier<T> fallback) {
        return breaker.<T>executeCompletionStage(() -> {
            clearStaleCaches();
            return redisCall.get();
        }).toCompletableFuture().handle((result, error) -> {
            if (error == null) {
                return result;
            }
            Throwable cause = error instanceof CompletionException && error.getCause() != null
                    ? error.getCause() : error;
            if (cause instanceof DataAccessException failed) {
                logFailure(operation, name, failed);
            } else if (!(cause instanceof CallNotPermittedException)) {
                throw new CompletionException(cause);
            }
            return fallback.get();
        });
    }

    private <T> T markStale(String name, T result) {
        staleCaches.add(name);
        return result;
    }

    /**
     * Runs inside a permitted Redis call, before it: clears every cache whose eviction was skipped. Normally the set is
     * empty and this is one read. If Redis fails here, the exception fails the call (recorded by the breaker) and the
     * cache stays in the set for the next try.
     */
    private void clearStaleCaches() {
        if (staleCaches.isEmpty()) {
            return;
        }
        // One thread clears; requests arriving meanwhile wait (only right after Redis came back) instead of reading
        // entries that are about to be cleared.
        synchronized (staleCaches) {
            for (String name : List.copyOf(staleCaches)) {
                staleCaches.remove(name);
                try {
                    delegate.clear(name, (keyPrefix.apply(name) + "*").getBytes(StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    staleCaches.add(name);
                    throw e;
                }
                log.info("Cleared cache '{}': its evictions were skipped while Redis was unavailable", name);
            }
        }
    }

    private static void logFailure(String operation, String name, DataAccessException failed) {
        log.warn("Redis cache {} on '{}' failed, skipping the cache: {}", operation, name, failed.getMessage());
    }
}
