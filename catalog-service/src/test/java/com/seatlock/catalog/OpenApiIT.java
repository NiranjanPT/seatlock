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
                .jsonPath("$.paths['/api/v1/theatres/{theatreId}/screens/{screenId}/layout'].put").exists()
                .jsonPath("$.paths['/api/v1/shows/{id}']").exists()
                .jsonPath("$.paths['/internal/v1/shows/{id}']").exists()
                .jsonPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer");
    }

    @Test
    void swaggerUiIsServed() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }
}
