package com.seatlock.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * CORS for cross-origin browser callers (CORS_ALLOWED_ORIGINS, by default the Vite dev origin): answered by the gateway
 * itself, never by a backend. The SPA normally needs none: it is served from the API's own origin (Vite proxy, nginx).
 */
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
    void preflightForTheBrowserAuthModeHeaderIsRefused() {
        // X-Auth-Client: web selects auth's cookie mode. Refusing it cross-origin means another site can never drive
        // the refresh cookie endpoints with fetch (the SPA itself is same-origin and needs no CORS).
        client.options().uri("/api/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, FRONTEND)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-auth-client")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS);

        assertThat(BackendStubs.totalRequests()).isZero();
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
