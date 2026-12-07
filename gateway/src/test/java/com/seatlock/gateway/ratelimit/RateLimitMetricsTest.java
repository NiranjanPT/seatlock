package com.seatlock.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class RateLimitMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RateLimitMetrics metrics = new RateLimitMetrics(registry);

    /** 3 policies x 3 outcomes, all at 0 from startup: dashboards and alerts never see "no data". */
    @Test
    void registersNineSeriesAtZero() {
        assertThat(registry.get("seatlock.gateway.rate.limit").counters()).hasSize(9)
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
        assertThat(registry.get("seatlock.gateway.rate.limit").counters())
                .extracting(counter -> counter.getId().getTag("outcome"))
                .containsOnly("allowed", "rejected", "fail_open");
    }

    @Test
    void countsEachDecisionUnderItsPolicyAndOutcome() {
        metrics.record(RateLimitPolicy.AUTH, RateLimitMetrics.Outcome.REJECTED);
        metrics.record(RateLimitPolicy.AUTH, RateLimitMetrics.Outcome.REJECTED);
        metrics.record(RateLimitPolicy.DEFAULT, RateLimitMetrics.Outcome.FAIL_OPEN);

        assertThat(counter("auth", "rejected").count()).isEqualTo(2);
        assertThat(counter("default", "fail_open").count()).isEqualTo(1);
        assertThat(counter("auth", "allowed").count()).isZero();
        assertThat(counter("booking-writes", "rejected").count()).isZero();
    }

    /** Only the two closed tags: never the rate-limit key (a user id or client IP) as a label. */
    @Test
    void tagsAreOnlyPolicyAndOutcome() {
        assertThat(counter("auth", "allowed").getId().getTags())
                .extracting(tag -> tag.getKey()).containsExactlyInAnyOrder("policy", "outcome");
    }

    private Counter counter(String policy, String outcome) {
        return registry.get("seatlock.gateway.rate.limit").tag("policy", policy).tag("outcome", outcome).counter();
    }
}
