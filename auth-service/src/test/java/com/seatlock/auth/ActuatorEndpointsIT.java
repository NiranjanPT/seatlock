package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Checks the operational endpoints that Kubernetes and Prometheus depend on. This is an IT now because the
 * application needs its database to start.
 */
class ActuatorEndpointsIT extends AbstractIntegrationTest {

    @Test
    void healthIsUp() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    /** Liveness never depends on an external system; readiness lists only what this service cannot work without. */
    @Test
    void livenessIsTheJvmOnlyAndReadinessIncludesTheDatabase() {
        assertThat(probeComponents("/actuator/health/liveness")).containsOnlyKeys("livenessState");
        assertThat(probeComponents("/actuator/health/readiness")).containsOnlyKeys("readinessState", "db");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> probeComponents(String path) {
        Map<String, Object> body = client.get().uri(path).exchange()
                .expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        assertThat(body).containsEntry("status", "UP");
        return (Map<String, Object>) body.get("components");
    }

    @Test
    void prometheusMetricsAreTaggedWithTheApplicationName() {
        String body = client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("application=\"auth-service\"");
        // Custom security metrics exist from startup (at 0), so dashboards and alerts never see "no data"
        assertThat(body).contains("seatlock_auth_logins_total{").contains("outcome=\"success\"")
                .contains("outcome=\"failure\"").contains("seatlock_auth_refresh_reuse_total{")
                .contains("seatlock_auth_refresh_grace_total{")
                .contains("seatlock_auth_admin_password_synced_total{");
    }

    /**
     * p95 dashboards and alerts need buckets: the shared seatlock-metrics.yml gives http.server.requests exactly our 9
     * SLO buckets (+Inf), not Micrometer's ~70 default ones.
     */
    @Test
    void httpServerRequestsHaveTheSharedLatencyBuckets() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();

        String body = client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).containsPattern(bucket("0.025")).containsPattern(bucket("0.25"))
                .containsPattern(bucket("10.0")).containsPattern(bucket("\\+Inf") + "[1-9]")
                // A default histogram would start at 1 ms
                .doesNotContainPattern(bucket("0.001"));
    }

    private static String bucket(String le) {
        return "http_server_requests_seconds_bucket\\{(?=[^}]*uri=\"/actuator/health\")(?=[^}]*le=\"" + le + "\")"
                + "[^}]*} ";
    }
}
