package com.seatlock.gateway.ratelimit;

import com.seatlock.gateway.config.GatewayProperties;
import com.seatlock.gateway.config.GatewayProperties.Bucket;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.cloud.gateway.filter.ratelimit.RateLimiter;
import org.springframework.cloud.gateway.filter.ratelimit.RedisRateLimiter;
import org.springframework.context.ApplicationContext;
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
 * <p>If Redis is unreachable, RedisRateLimiter <b>allows</b> the request (fails open) and logs the error: an outage of
 * the rate limiter should not take the whole site down. The cost is that limits, including the login brute-force limit,
 * are not enforced until Redis is back.
 */
@Component
public class RateLimiters {

    private final Map<RateLimitPolicy, RedisRateLimiter> limiters = new EnumMap<>(RateLimitPolicy.class);
    private final Map<RateLimitPolicy, Bucket> buckets;

    public RateLimiters(GatewayProperties properties, ApplicationContext context) {
        this.buckets = new EnumMap<>(properties.rateLimit());
        buckets.forEach((policy, bucket) -> {
            RedisRateLimiter limiter = new RedisRateLimiter(
                    bucket.replenishRate(), bucket.burstCapacity(), bucket.requestedTokens());
            limiter.setApplicationContext(context);
            limiters.put(policy, limiter);
        });
    }

    /** Takes {@code requested-tokens} from the key's bucket; the response says whether it was allowed. */
    public Mono<RateLimiter.Response> isAllowed(RateLimitPolicy policy, String key) {
        // The first argument is RedisRateLimiter's "route id", only used to look up per-route config; the policy id
        // has none, so the limiter's own default (the bucket above) applies.
        return limiters.get(policy).isAllowed(policy.id(), key);
    }

    public Bucket bucket(RateLimitPolicy policy) {
        return buckets.get(policy);
    }
}
