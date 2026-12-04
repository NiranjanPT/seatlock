package com.seatlock.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/** CORS for the React app on http://localhost:5173: answered by the gateway itself, never by a backend. */
class CorsIT extends AbstractGatewayIT {

    private static final String FRONTEND = "http://localhost:5173";

    @Test
    void preflightFromTheFrontendIsAllowedWithoutATokenAndWithoutABackendCall() {
        client.options().uri("/api/v1/bookings")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS,
                        "authorization, content-type, idempotency-key, x-correlation-id")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND)
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, methods -> assertThat(methods).contains("POST"))
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, headers -> assertThat(headers.toLowerCase())
                        .contains("authorization", "content-type", "idempotency-key", "x-correlation-id"))
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "3600")
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS);

        assertThat(BackendStubs.totalRequests()).isZero();
    }

    @Test
    void preflightFromAnotherOriginIsRefused() {
        client.options().uri("/api/v1/bookings")
                .header(HttpHeaders.ORIGIN, "https://evil.example")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);

        assertThat(BackendStubs.totalRequests()).isZero();
    }

    @Test
    void preflightForAHeaderOutsideTheListIsRefused() {
        client.options().uri("/api/v1/bookings")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-user-id")
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void actualResponseExposesTheHeadersTheFrontendReads() {
        client.get().uri("/api/v1/movies")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, FRONTEND)
                .expectHeader().value(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, exposed -> assertThat(exposed)
                        .contains("Location", "X-Correlation-Id", "Idempotent-Replayed", "Retry-After"));
    }

    @Test
    void actualRequestFromAnotherOriginIsRefused() {
        client.get().uri("/api/v1/movies")
                .header(HttpHeaders.ORIGIN, "https://evil.example")
                .exchange()
                .expectStatus().isForbidden();
        assertThat(BackendStubs.totalRequests()).isZero();
    }
}
