package com.seatlock.gateway.config;

import com.seatlock.gateway.ratelimit.RateLimitPolicy;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.EnumSet;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.gateway.*}: everything about the gateway that differs between environments. Each value has a local
 * default in {@code application.yml} and an environment variable for Kubernetes (e.g. {@code BOOKING_SERVICE_URL}).
 *
 * @param routes         base URLs of the backends
 * @param maxRequestSize largest request body accepted (413 above it)
 * @param trustedProxies how many proxies in front of the gateway append to {@code X-Forwarded-For}: 0 = use the TCP
 *                       peer address; 1 = behind one ingress. Used to find the client IP for anonymous rate limits.
 * @param rateLimit      one token bucket configuration per {@link RateLimitPolicy}
 */
@Validated
@ConfigurationProperties("seatlock.gateway")
public record GatewayProperties(
        @Valid @NotNull Routes routes,
        @NotNull DataSize maxRequestSize,
        @Min(0) int trustedProxies,
        @NotNull Map<RateLimitPolicy, @Valid Bucket> rateLimit) {

    /** Fails startup if a policy has no configuration, instead of failing on the first matching request. */
    @AssertTrue(message = "needs a bucket for every policy: default, auth, booking-writes")
    public boolean isEveryPolicyConfigured() {
        return rateLimit != null && rateLimit.keySet().containsAll(EnumSet.allOf(RateLimitPolicy.class));
    }

    /** Backend base URLs ({@code AUTH_SERVICE_URL}, {@code CATALOG_SERVICE_URL}, {@code BOOKING_SERVICE_URL}). */
    public record Routes(
            @NotNull URI authServiceUrl,
            @NotNull URI catalogServiceUrl,
            @NotNull URI bookingServiceUrl) {
    }

    /**
     * A token bucket for {@code RedisRateLimiter}: every request costs {@code requestedTokens}; {@code replenishRate}
     * tokens are added per second, up to {@code burstCapacity}. Sustained rate = replenishRate / requestedTokens per
     * second, so 1 token/s with a cost of 6 means one request every 6 s (10 per minute).
     */
    public record Bucket(@Min(1) int replenishRate, @Min(1) long burstCapacity, @Min(1) int requestedTokens) {

        /** A bucket smaller than one request's cost would refuse every request. */
        @AssertTrue(message = "burst-capacity must be at least requested-tokens")
        public boolean isBurstEnoughForOneRequest() {
            return burstCapacity >= requestedTokens;
        }

        /**
         * Seconds until a refused client has enough tokens for one more request: cost / refill, rounded up, at least 1.
         * Sent as {@code Retry-After}.
         */
        public long retryAfterSeconds() {
            return Math.max(1, (requestedTokens + replenishRate - 1) / replenishRate);
        }
    }
}
