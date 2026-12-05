package com.seatlock.auth;

import org.junit.jupiter.api.Test;

/** The OpenAPI document is generated, public, and describes the auth endpoints and the bearer scheme. */
class OpenApiIT extends AbstractIntegrationTest {

    @Test
    void apiDocsListTheAuthEndpointsAndTheBearerScheme() {
        client.get().uri("/v3/api-docs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.info.title").isEqualTo("SeatLock Auth API")
                .jsonPath("$.paths['/api/v1/auth/login'].post").exists()
                .jsonPath("$.paths['/api/v1/auth/refresh'].post").exists()
                .jsonPath("$.paths['/api/v1/users/me'].get").exists()
                .jsonPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer")
                .jsonPath("$.servers[0].url").isEqualTo("/")
                .jsonPath("$.paths['/api/v1/users/me'].get.security[0].bearerAuth").exists()
                .jsonPath("$.paths['/api/v1/auth/login'].post.security").doesNotExist();
    }

    @Test
    void webModeIsDocumentedOnTheSameOperations() {
        // Two handler methods share each path (API mode and web mode); springdoc merges them into one operation
        client.get().uri("/v3/api-docs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.paths['/api/v1/auth/login'].post.requestBody").exists()
                .jsonPath("$.paths['/api/v1/auth/refresh'].post.parameters[?(@.name == 'X-Auth-Client')]").exists()
                .jsonPath("$.paths['/api/v1/auth/logout'].post.parameters[?(@.name == 'X-Auth-Client')]").exists();
    }

    @Test
    void swaggerUiIsServed() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }
}
