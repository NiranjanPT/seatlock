package com.seatlock.gateway.ratelimit;

import com.seatlock.gateway.config.GatewayProperties;
import com.seatlock.gateway.config.GatewayProperties.Bucket;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.reactor.circuitbreaker.operator.CircuitBreakerOperator;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * One Spring Cloud Gateway {@link RedisRateLimiter} per {@link RateLimitPolicy}.
 *
 * <p>RedisRateLimiter runs a token-bucket Lua script in Redis: reading the bucket, refilling it for the elapsed time and
 * taking tokens happen atomically in one round trip, and every gateway replica shares the same buckets. An in-memory
 * limiter would give each replica its own budget (3 replicas = 3x the limit).
 *
 * <p>The limiters are deliberately not beans: SCG's auto-configuration injects "the" {@code RateLimiter} into its
 * {@code RequestRateLimiter} filter factory and would fail on three. Instead each one is handed the application context,
 * which is how a RedisRateLimiter bean finds the reactive Redis template and the Lua script bean.
 *
 * <p><b>Redis down = fail open, fast.</b> If Redis is unreachable the request is <b>allowed</b>: an outage of the rate
 * limiter should not take the whole site down. The cost is that limits, including the login brute-force limit, are not
 * enforced until Redis is back. Every call goes through the {@code redis} circuit breaker
 * ({@code RedisCircuitBreakerConfig}), so after a few failures Redis is skipped entirely and requests stop paying the
 * Redis timeout (500 ms) each. Allowed-because-Redis-failed answers carry no {@code X-RateLimit-*} headers.
 *
 * <p><b>Why the {@code -1} check:</b> RedisRateLimiter catches Redis errors itself and answers "allowed, remaining
 * {@code -1}". A breaker around it would only ever see successes, so that answer is turned into a
 * {@link RedisRateLimiterUnavailableException} <i>inside</i> the breaker (recorded as a failure) and into the fail-open
 * answer outside it. The token-bucket script never returns a negative count, so {@code -1} cannot be a real answer.
 * {@code RedisCircuitBreakerIT} pins this behaviour: an SCG upgrade that changes it fails that test.
 */
@Component
public class RateLimiters {

    /** What SCG's RedisRateLimiter puts in {@code X-RateLimit-Remaining} when it could not reach Redis. */
    private static final String REDIS_FAILED = "-1";

    /** Allowed, no rate-limit headers: the answer while Redis is unavailable. */
    private static final RateLimiter.Response FAIL_OPEN = new RateLimiter.Response(true, Map.of());

    private final Map<RateLimitPolicy, RedisRateLimiter> limiters = new EnumMap<>(RateLimitPolicy.class);
    private final Map<RateLimitPolicy, Bucket> buckets;
    private final CircuitBreaker redisCircuitBreaker;
    private final RateLimitMetrics metrics;

    public RateLimiters(GatewayProperties properties, ApplicationContext context, CircuitBreaker redisCircuitBreaker,
            RateLimitMetrics metrics) {
        this.redisCircuitBreaker = redisCircuitBreaker;
        this.metrics = metrics;
        this.buckets = new EnumMap<>(properties.rateLimit());
        buckets.forEach((policy, bucket) -> {
            RedisRateLimiter limiter = new RedisRateLimiter(
                    bucket.replenishRate(), bucket.burstCapacity(), bucket.requestedTokens());
            limiter.setApplicationContext(context);
            limiters.put(policy, limiter);
        });
    }

    /**
     * Takes {@code requested-tokens} from the key's bucket; the response says whether it was allowed. Never fails:
     * when Redis is unavailable (or skipped by the open breaker) the request is allowed.
     */
    public Mono<RateLimiter.Response> isAllowed(RateLimitPolicy policy, String key) {
        // The first argument is RedisRateLimiter's "route id", only used to look up per-route config; the policy id
        // has none, so the limiter's own default (the bucket above) applies.
        return limiters.get(policy).isAllowed(policy.id(), key)
                .flatMap(RateLimiters::errorIfRedisFailed)
                // Records the outcome and duration; while open, never subscribes upstream (Redis is not called)
                .transformDeferred(CircuitBreakerOperator.of(redisCircuitBreaker))
                .onErrorResume(RateLimiters::isRedisUnavailable, RateLimiters::failOpen)
                .doOnNext(response -> metrics.record(policy, outcome(response)));
    }

    /** FAIL_OPEN is only ever returned by {@link #failOpen}, so the identity check says "allowed without a check". */
    private static RateLimitMetrics.Outcome outcome(RateLimiter.Response response) {
        if (response == FAIL_OPEN) {
            return RateLimitMetrics.Outcome.FAIL_OPEN;
        }
        return response.isAllowed() ? RateLimitMetrics.Outcome.ALLOWED : RateLimitMetrics.Outcome.REJECTED;
    }

    public Bucket bucket(RateLimitPolicy policy) {
        return buckets.get(policy);
    }

    private static Mono<RateLimiter.Response> errorIfRedisFailed(RateLimiter.Response response) {
        if (REDIS_FAILED.equals(response.getHeaders().get(RedisRateLimiter.REMAINING_HEADER))) {
            return Mono.error(new RedisRateLimiterUnavailableException("Rate limiter could not reach Redis"));
        }
        return Mono.just(response);
    }

    private static boolean isRedisUnavailable(Throwable error) {
        return error instanceof DataAccessException || error instanceof CallNotPermittedException;
    }

    /**
     * No log line here: RedisRateLimiter already logs each real failure at ERROR with its cause (a few, until the
     * breaker opens), the breaker logs its state changes, and skipped calls while it is open are counted as
     * {@code not_permitted} in the metrics instead of flooding the log. Each request let through this way is counted
     * as {@code seatlock_gateway_rate_limit_total{outcome="fail_open"}} ({@link RateLimitMetrics}).
     */
    private static Mono<RateLimiter.Response> failOpen(Throwable error) {
        return Mono.just(FAIL_OPEN);
    }
}
