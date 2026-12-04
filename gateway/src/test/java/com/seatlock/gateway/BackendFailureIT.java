package com.seatlock.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.seatlock.gateway.support.TestTokens;
import com.seatlock.gateway.support.TestcontainersConfiguration;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * A backend that is down → 503, a backend that is too slow → 504; both as ProblemDetail with a correlation id and
 * without internals (exception names, host names, stack traces). Own context: catalog points at a closed port, booking
 * at a WireMock that answers after 3 s, and the gateway's response timeout is 1 s.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webflux.httpclient.response-timeout=1s")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class BackendFailureIT {

    private static final WireMockServer SLOW_BOOKING = new WireMockServer(options().dynamicPort());

    @DynamicPropertySource
    static void backends(DynamicPropertyRegistry registry) {
        SLOW_BOOKING.start();
        SLOW_BOOKING.stubFor(any(anyUrl()).willReturn(okJson("{}").withFixedDelay(3000)));
        // Port 1 is privileged (no unprivileged process can listen there), so a connection is always refused. A port
        // freed by `new ServerSocket(0)` is not safe: this test's own gateway (RANDOM_PORT) could be given that same
        // port, and then proxied every request to itself in a loop until the rate limiter answered 429.
        int closedPort = 1;
        registry.add("seatlock.gateway.routes.catalog-service-url", () -> "http://localhost:" + closedPort);
        registry.add("seatlock.gateway.routes.booking-service-url", SLOW_BOOKING::baseUrl);
        registry.add("seatlock.gateway.routes.auth-service-url", () -> "http://localhost:" + closedPort);
    }

    @AfterAll
    static void stop() {
        SLOW_BOOKING.stop();
    }

    @Value("${local.server.port}")
    private int port;

    private WebTestClient client;

    @BeforeEach
    void client() {
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10)).build();
    }

    @Test
    void backendDownIs503ProblemDetail() {
        WebTestClient.ResponseSpec response = client.get().uri("/api/v1/movies")
                .header("X-Correlation-Id", "down-1")
                .exchange();
        SecureHeadersIT.assertSecureHeaders(response);
        byte[] body = response
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "5")
                .expectHeader().valueEquals("X-Correlation-Id", "down-1")
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:service-unavailable")
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.correlationId").isEqualTo("down-1")
                .returnResult().getResponseBody();

        assertThat(new String(body)).doesNotContainIgnoringCase("exception")
                .doesNotContain("localhost").doesNotContain("trace");
    }

    @Test
    void slowBackendIs504ProblemDetail() {
        long start = System.nanoTime();
        WebTestClient.ResponseSpec response = client.get().uri("/api/v1/bookings/me")
                .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(TestTokens.user(UUID.randomUUID())))
                .exchange();
        SecureHeadersIT.assertSecureHeaders(response);
        byte[] body = response
                .expectStatus().isEqualTo(504)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:gateway-timeout")
                .jsonPath("$.status").isEqualTo(504)
                .jsonPath("$.correlationId").isNotEmpty()
                .returnResult().getResponseBody();

        assertThat(Duration.ofNanos(System.nanoTime() - start)).as("gave up after the 1 s timeout")
                .isLessThan(Duration.ofMillis(2900));
        assertThat(new String(body)).doesNotContainIgnoringCase("exception").doesNotContain("localhost");
    }
}
