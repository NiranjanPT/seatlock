package com.seatlock.gateway.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * {@code seatlock_gateway_rate_limit_total{policy, outcome}}: every rate-limit decision the gateway makes.
 *
 * <ul>
 *   <li>{@code rejected}: refused with 429. A burst on {@code policy="auth"} is brute force or credential stuffing;
 *       on {@code booking-writes}, seat-hoarding bots. (The per-route view, 429 by {@code routeId}, is also in
 *       {@code spring_cloud_gateway_requests_seconds_count}; this one says which bucket ran dry.)</li>
 *   <li>{@code fail_open}: allowed only because Redis was unreachable, so <b>no limit was enforced</b>, the login
 *       brute-force limit included (the documented trade-off, see {@link RateLimiters}). Nothing else counts this: the
 *       breaker metrics say Redis is down, not how many requests went through unchecked. Alert RateLimiterFailOpen.</li>
 *   <li>{@code allowed}: within the limit (the denominator for a rejection ratio).</li>
 * </ul>
 *
 * <p>Low cardinality on purpose: 3 policies x 3 outcomes = 9 series, all registered at startup (0, never "no data").
 * Never the rate-limit key (user id or client IP) as a tag: that would be one series per user.
 */
@Component
public class RateLimitMetrics {

    /** The decision for one request. */
    public enum Outcome {
        ALLOWED("allowed"),
        REJECTED("rejected"),
        FAIL_OPEN("fail_open");

        private final String tag;

        Outcome(String tag) {
            this.tag = tag;
        }

        public String tag() {
            return tag;
        }
    }

    private final Map<RateLimitPolicy, Map<Outcome, Counter>> counters = new EnumMap<>(RateLimitPolicy.class);

    public RateLimitMetrics(MeterRegistry registry) {
        for (RateLimitPolicy policy : RateLimitPolicy.values()) {
            Map<Outcome, Counter> byOutcome = new EnumMap<>(Outcome.class);
            for (Outcome outcome : Outcome.values()) {
                byOutcome.put(outcome, Counter.builder("seatlock.gateway.rate.limit")
                        .description("Rate-limit decisions per policy: allowed, rejected (429) or fail_open (Redis down)")
                        .tag("policy", policy.id())
                        .tag("outcome", outcome.tag())
                        .register(registry));
            }
            counters.put(policy, byOutcome);
        }
    }

    public void record(RateLimitPolicy policy, Outcome outcome) {
        counters.get(policy).get(outcome).increment();
    }
}
