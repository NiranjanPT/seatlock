package com.seatlock.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * The operational endpoints that Kubernetes and Prometheus depend on, and nothing more: the gateway's own actuator
 * endpoints (routes, env, ...) stay unexposed.
 */
class ActuatorEndpointsIT extends AbstractGatewayIT {

    @Test
    void healthAndProbesAreUp() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/actuator/health/liveness").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP");
        client.get().uri("/actuator/health/readiness").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    /** Neither probe depends on Redis or a backend: those failing must not take every gateway pod out of service. */
    @Test
    void probesListOnlyTheGatewaysOwnState() {
        client.get().uri("/actuator/health/liveness").exchange().expectBody()
                .jsonPath("$.components.length()").isEqualTo(1)
                .jsonPath("$.components.livenessState.status").isEqualTo("UP");
        client.get().uri("/actuator/health/readiness").exchange().expectBody()
                .jsonPath("$.components.length()").isEqualTo(1)
                .jsonPath("$.components.readinessState.status").isEqualTo("UP");
        // Redis still shows in the overall health (dashboards, debugging)
        client.get().uri("/actuator/health").exchange().expectBody()
                .jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void prometheusHasTheApplicationTagAndPerRouteMetrics() {
        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();

        client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(body -> assertThat(body)
                        .contains("application=\"gateway\"")
                        .containsPattern("spring_cloud_gateway_requests_seconds_count\\{.*routeId=\"catalog\"")
                        // p95 per route needs buckets (seatlock-metrics.yml): our 9 SLO buckets, not the default ~70
                        .containsPattern(routeBucket("0.25")).containsPattern(routeBucket("\\+Inf") + "[1-9]")
                        .doesNotContainPattern(routeBucket("0.001")));
    }

    private static String routeBucket(String le) {
        return "spring_cloud_gateway_requests_seconds_bucket\\{(?=[^}]*routeId=\"catalog\")(?=[^}]*le=\"" + le
                + "\")[^}]*} ";
    }

    /**
     * Regression (found in the P6 smoke test): refusals made by the gateway itself must be counted too, otherwise
     * brute force (401/429) and oversized bodies (413) never show up in Prometheus and cannot be alerted on.
     */
    @Test
    void gatewayRefusalsAreCountedPerRoute() {
        client.get().uri("/api/v1/bookings/me").exchange().expectStatus().isUnauthorized();
        for (int i = 0; i < 4; i++) {
            client.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange();
        }
        client.post().uri("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new byte[1024 * 1024 + 1]).exchange().expectStatus().isEqualTo(413);

        client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(body -> assertThat(body)
                        .containsPattern(series("booking", "401"))
                        .containsPattern(series("auth", "429"))
                        .containsPattern(series("auth", "413"))
                        // The same 429s by bucket (RateLimitMetrics): the login burst ran the auth bucket dry
                        .containsPattern(decisions("auth", "rejected") + "[1-9]")
                        .containsPattern(decisions("auth", "allowed") + "[1-9]")
                        .containsPattern(decisions("auth", "fail_open")));
    }

    private static String decisions(String policy, String outcome) {
        return "seatlock_gateway_rate_limit_total\\{(?=[^}]*outcome=\"" + outcome + "\")(?=[^}]*policy=\"" + policy
                + "\")[^}]*} ";
    }

    private static String series(String routeId, String status) {
        return "spring_cloud_gateway_requests_seconds_count\\{(?=[^}]*httpStatusCode=\"" + status + "\")"
                + "(?=[^}]*routeId=\"" + routeId + "\")[^}]*} [1-9]";
    }

    @Test
    void gatewayInternalsAreNotExposed() {
        client.get().uri("/actuator/gateway/routes").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/env").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/heapdump").exchange().expectStatus().isNotFound();
    }
}
