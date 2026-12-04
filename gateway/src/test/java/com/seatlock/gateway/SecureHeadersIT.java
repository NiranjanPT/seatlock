package com.seatlock.gateway;

import com.seatlock.gateway.support.AbstractGatewayIT;
import java.net.URI;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * The gateway's own refusals carry the same security headers as proxied responses (they used to skip SCG's
 * SecureHeaders filter, which only runs after a successful chain). 503/504 are checked in {@code BackendFailureIT},
 * which has unreachable and slow backends.
 */
class SecureHeadersIT extends AbstractGatewayIT {

    /** The headers every gateway response must carry; HSTS stays off locally (no TLS). */
    static void assertSecureHeaders(WebTestClient.ResponseSpec response) {
        response.expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().exists("Content-Security-Policy")
                .expectHeader().valueEquals("X-XSS-Protection", "0")
                .expectHeader().doesNotExist("Strict-Transport-Security");
    }

    @Test
    void unauthorized401() {
        assertSecureHeaders(client.get().uri("/api/v1/bookings/me").exchange().expectStatus().isUnauthorized());
    }

    @Test
    void unknownPath404() {
        assertSecureHeaders(client.get().uri("/no/such/path").exchange().expectStatus().isNotFound());
    }

    @Test
    void internalPath404() {
        assertSecureHeaders(client.get().uri("/internal/v1/shows/x").exchange().expectStatus().isNotFound());
    }

    @Test
    void malformedPath400() {
        // A ready-made URI: uri(String) would encode the '%' again
        assertSecureHeaders(client.get().uri(URI.create(baseUrl() + "/api/v1/shows/..%2f..%2finternal")).exchange()
                .expectStatus().isBadRequest());
    }

    @Test
    void payloadTooLarge413() {
        assertSecureHeaders(client.post().uri("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new byte[1024 * 1024 + 1])
                .exchange()
                .expectStatus().isEqualTo(413));
    }

    @Test
    void tooManyRequests429() {
        for (int i = 0; i < 3; i++) {
            login();
        }
        assertSecureHeaders(login().expectStatus().isEqualTo(429));
    }

    @Test
    void proxiedResponsesStillHaveThem() {
        assertSecureHeaders(client.get().uri("/api/v1/movies").exchange().expectStatus().isOk());
    }

    private WebTestClient.ResponseSpec login() {
        return client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"email\":\"a@b.c\",\"password\":\"x\"}")
                .exchange();
    }
}
