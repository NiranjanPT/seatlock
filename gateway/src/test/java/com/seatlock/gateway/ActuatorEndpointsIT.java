package com.seatlock.gateway;

import com.seatlock.gateway.support.AbstractGatewayIT;
import org.junit.jupiter.api.Test;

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

    @Test
    void prometheusHasTheApplicationTagAndPerRouteMetrics() {
        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();

        client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(body -> org.assertj.core.api.Assertions.assertThat(body)
                        .contains("application=\"gateway\"")
                        .containsPattern("spring_cloud_gateway_requests_seconds_count\\{.*routeId=\"catalog\""));
    }

    @Test
    void gatewayInternalsAreNotExposed() {
        client.get().uri("/actuator/gateway/routes").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/env").exchange().expectStatus().isNotFound();
        client.get().uri("/actuator/heapdump").exchange().expectStatus().isNotFound();
    }
}
