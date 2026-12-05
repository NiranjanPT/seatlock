package com.seatlock.catalog;

import org.junit.jupiter.api.Test;

/** The OpenAPI document lists the public, admin and internal endpoints and the bearer scheme. */
class OpenApiIT extends AbstractIntegrationTest {

    @Test
    void apiDocsDescribeTheCatalogEndpoints() {
        client.get().uri("/v3/api-docs")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.info.title").isEqualTo("SeatLock Catalog API")
                .jsonPath("$.paths['/api/v1/movies']").exists()
                .jsonPath("$.paths['/api/v1/movies/{id}/shows']").exists()
                .jsonPath("$.paths['/api/v1/movies/filters'].get").exists()
                .jsonPath("$.paths['/api/v1/theatres/{theatreId}/screens/{screenId}/layout'].put").exists()
                .jsonPath("$.paths['/api/v1/shows/{id}']").exists()
                .jsonPath("$.paths['/api/v1/admin/overview'].get").exists()
                .jsonPath("$.paths['/api/v1/admin/shows'].get.security[0].bearerAuth").exists()
                // booking's internal endpoint is not part of the public API (springdoc.paths-to-exclude)
                .jsonPath("$.paths['/internal/v1/shows/{id}']").doesNotExist()
                .jsonPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer")
                // Relative: "Try it out" calls whichever origin served the docs (the gateway, in its Swagger UI)
                .jsonPath("$.servers[0].url").isEqualTo("/")
                // Admin writes send the token after "Authorize"; public reads do not need it
                .jsonPath("$.paths['/api/v1/movies'].post.security[0].bearerAuth").exists()
                .jsonPath("$.paths['/api/v1/movies'].get.security").doesNotExist();
    }

    @Test
    void swaggerUiIsServed() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }
}
