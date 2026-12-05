package com.seatlock.booking;

import com.seatlock.common.web.CorrelationIds;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * One error format for every error: Spring MVC's own errors (unknown path, wrong method, unreadable body) get a typed
 * {@code urn:seatlock:problem:*} type instead of {@code about:blank}, by the same rule as the gateway, and every
 * problem (MVC, domain or security) carries the request's {@code correlationId}.
 */
class ProblemDetailIT extends AbstractIntegrationTest {

    private String userToken() {
        return bearer(tokenFor(UUID.randomUUID()));
    }

    @Test
    void unknownPathIsATypedNotFoundWithTheCorrelationId() {
        client.get().uri("/api/v1/no-such-endpoint")
                .header(HttpHeaders.AUTHORIZATION, userToken())
                .header(CorrelationIds.HEADER, "problem-it-404")
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found")
                .jsonPath("$.title").isEqualTo("Not Found")
                .jsonPath("$.correlationId").isEqualTo("problem-it-404");
    }

    @Test
    void wrongMethodIsATypedMethodNotAllowed() {
        client.put().uri("/api/v1/bookings/me")
                .header(HttpHeaders.AUTHORIZATION, userToken())
                .header(CorrelationIds.HEADER, "problem-it-405")
                .exchange()
                .expectStatus().isEqualTo(405)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:method-not-allowed")
                .jsonPath("$.correlationId").isEqualTo("problem-it-405");
    }

    @Test
    void unreadableJsonIsATypedBadRequest() {
        client.post().uri("/api/v1/shows/{showId}/holds", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, userToken())
                .header(CorrelationIds.HEADER, "problem-it-400")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{not json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:bad-request")
                .jsonPath("$.correlationId").isEqualTo("problem-it-400");
    }

    @Test
    void domainProblemsCarryTheCorrelationIdToo() {
        client.get().uri("/api/v1/bookings/{id}", UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, userToken())
                .header(CorrelationIds.HEADER, "problem-it-domain")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found")
                .jsonPath("$.correlationId").isEqualTo("problem-it-domain");
    }

    @Test
    void securityRefusalsCarryTheCorrelationId() {
        client.get().uri("/api/v1/bookings/me")
                .header(CorrelationIds.HEADER, "problem-it-401")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized")
                .jsonPath("$.correlationId").isEqualTo("problem-it-401");
    }
}
