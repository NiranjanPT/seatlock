package com.seatlock.catalog.config;

import com.seatlock.catalog.api.dto.MovieFiltersResponse;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieShowtimesResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import org.springframework.boot.cache.autoconfigure.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.cache.interceptor.LoggingCacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.BatchStrategies;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.JacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

/**
 * Redis read cache for movie and show reads.
 *
 * <ul>
 *   <li><b>JSON, one concrete type per cache:</b> each cache has a {@link JacksonJsonRedisSerializer} for exactly the
 *       record it stores. No JDK serialization (opaque bytes, every class {@code Serializable}) and no polymorphic
 *       "default typing" (class names inside the JSON): a value in Redis can only ever become that one DTO, which rules
 *       out Jackson deserialization-gadget attacks and keeps values readable in {@code redis-cli}.</li>
 *   <li><b>A TTL per cache</b> ({@link CacheProperties}); admin writes evict entries straight away.</li>
 *   <li><b>Unknown cache names fail</b> ({@code disableCreateOnMissingCache}) instead of silently getting a default
 *       configuration.</li>
 *   <li><b>Eviction uses SCAN, not KEYS:</b> {@code allEntries = true} must find a cache's keys; {@code KEYS} blocks
 *       the single-threaded Redis (which also holds booking's seat locks) while it walks every key.</li>
 *   <li><b>Evictions wait for the commit</b> ({@code transactionAware}): evicting before the database transaction
 *       commits would let a concurrent read re-cache the old row for a whole TTL.</li>
 *   <li><b>Redis trouble never breaks or slows a request:</b> every Redis command goes through the {@code redis}
 *       circuit breaker ({@link CircuitBreakingRedisCacheWriter}). A failed or skipped read is a miss and PostgreSQL
 *       answers; after a few failures the breaker opens and Redis is not even tried. Evictions skipped meanwhile clear
 *       the affected caches as soon as Redis answers again, so no stale entry survives the outage.</li>
 *   <li><b>Unreadable entries</b> (e.g. a value this code cannot deserialise) are not Redis outages and do not count
 *       for the breaker: {@link LoggingCacheErrorHandler} logs them and the call falls through to PostgreSQL.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableCaching
public class CacheConfig implements CachingConfigurer {

    /** Keys look like {@code catalog::movie:v1::<uuid>}: the service prefix keeps them apart from booking's keys. */
    static final String KEY_PREFIX = "catalog::";

    @Override
    public CacheErrorHandler errorHandler() {
        return new LoggingCacheErrorHandler(CacheConfig.class.getName(), false);
    }

    @Bean
    RedisCacheManagerBuilderCustomizer catalogCaches(JsonMapper jsonMapper, CacheProperties properties,
            RedisConnectionFactory connectionFactory, CircuitBreaker redisCircuitBreaker) {
        CacheProperties.Ttl ttl = properties.ttl();
        JavaType moviePage = jsonMapper.getTypeFactory()
                .constructParametricType(PageResponse.class, MovieSummaryResponse.class);
        return builder -> builder
                .cacheWriter(new CircuitBreakingRedisCacheWriter(
                        // Immediate (synchronous) writes: with Lettuce, puts, evictions and clears are otherwise
                        // fire-and-forget, so their failures would never reach the breaker, a failed eviction would not
                        // be noticed, and the post-outage clear could still be running when the next read comes in
                        RedisCacheWriter.create(connectionFactory,
                                writer -> writer.batchStrategy(BatchStrategies.scan(500)).immediateWrites()),
                        redisCircuitBreaker, CacheConfig::keyPrefix))
                .disableCreateOnMissingCache()
                .transactionAware()
                .withCacheConfiguration(CacheNames.MOVIES,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, moviePage), ttl.movies()))
                .withCacheConfiguration(CacheNames.MOVIE,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, MovieResponse.class), ttl.movie()))
                .withCacheConfiguration(CacheNames.MOVIE_SHOWS,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, MovieShowtimesResponse.class),
                                ttl.movieShows()))
                .withCacheConfiguration(CacheNames.SHOW,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, ShowDetailsResponse.class), ttl.show()))
                .withCacheConfiguration(CacheNames.SHOW_SEATING,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, ShowSeatingInfo.class),
                                ttl.showSeating()))
                .withCacheConfiguration(CacheNames.MOVIE_FILTERS,
                        cache(new JacksonJsonRedisSerializer<>(jsonMapper, MovieFiltersResponse.class),
                                ttl.movieFilters()));
    }

    /** {@code catalog::<cache name>::}, the start of every key of that cache. */
    static String keyPrefix(String cacheName) {
        return KEY_PREFIX + cacheName + "::";
    }

    private static RedisCacheConfiguration cache(JacksonJsonRedisSerializer<?> serializer, Duration ttl) {
        return RedisCacheConfiguration.defaultCacheConfig()
                .entryTtl(ttl)
                .disableCachingNullValues()
                .computePrefixWith(CacheConfig::keyPrefix)
                .serializeKeysWith(SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(SerializationPair.fromSerializer(serializer));
    }
}
