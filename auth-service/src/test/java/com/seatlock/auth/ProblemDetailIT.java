package com.seatlock.auth;

import com.seatlock.common.web.CorrelationIds;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * One error format for every error: Spring MVC's own errors (unknown path, wrong method, unreadable body) get a typed
 * {@code urn:seatlock:problem:*} type instead of {@code about:blank}, by the same rule as the gateway, and every
 * problem (MVC, domain or security) carries the request's {@code correlationId}.
 */
class ProblemDetailIT extends AbstractIntegrationTest {

    @Test
    void unknownPathIsATypedNotFoundWithTheCorrelationId() {
        String token = registerAndLogin(uniqueEmail()).accessToken();

        client.get().uri("/api/v1/auth/no-such-endpoint")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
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
        String token = registerAndLogin(uniqueEmail()).accessToken();

        client.get().uri("/api/v1/auth/login")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(CorrelationIds.HEADER, "problem-it-405")
                .exchange()
                .expectStatus().isEqualTo(405)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:method-not-allowed")
                .jsonPath("$.correlationId").isEqualTo("problem-it-405");
    }

    @Test
    void unreadableJsonIsATypedBadRequest() {
        client.post().uri("/api/v1/auth/login")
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
    void domainAndValidationProblemsCarryTheCorrelationIdToo() {
        client.post().uri("/api/v1/auth/login")
                .header(CorrelationIds.HEADER, "problem-it-domain")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"email\": \"" + uniqueEmail() + "\", \"password\": \"wrong-password-123\"}")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-credentials")
                .jsonPath("$.correlationId").isEqualTo("problem-it-domain");

        client.post().uri("/api/v1/auth/register")
                .header(CorrelationIds.HEADER, "problem-it-validation")
                .contentType(MediaType.APPLICATION_JSON)
                .body("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                .jsonPath("$.correlationId").isEqualTo("problem-it-validation");
    }

    @Test
    void securityRefusalsCarryTheCorrelationId() {
        client.get().uri("/api/v1/auth/no-such-endpoint")
                .header(CorrelationIds.HEADER, "problem-it-401")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized")
                .jsonPath("$.correlationId").isEqualTo("problem-it-401");
    }
}
