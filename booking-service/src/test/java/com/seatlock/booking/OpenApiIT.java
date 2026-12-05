package com.seatlock.booking;

import org.junit.jupiter.api.Test;

/** The OpenAPI document lists the booking endpoints and the bearer scheme. */
class OpenApiIT extends AbstractIntegrationTest {

    @Test
    void apiDocsDescribeTheBookingEndpoints() {
        client.get().uri("/v3/api-docs")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.info.title").isEqualTo("SeatLock Booking API")
                .jsonPath("$.paths['/api/v1/shows/{showId}/holds'].post").exists()
                .jsonPath("$.paths['/api/v1/shows/{showId}/holds/{holdId}'].delete").exists()
                .jsonPath("$.paths['/api/v1/shows/{showId}/holds/me'].get").exists()
                .jsonPath("$.paths['/api/v1/shows/{showId}/seats'].get").exists()
                .jsonPath("$.paths['/api/v1/analytics/occupancy'].get.parameters[*].name")
                .value(names -> org.assertj.core.api.Assertions.assertThat(names.toString())
                        .contains("showId", "from", "to", "limit"))
                .jsonPath("$.components.securitySchemes.bearerAuth.scheme").isEqualTo("bearer")
                .jsonPath("$.servers[0].url").isEqualTo("/")
                .jsonPath("$.paths['/api/v1/bookings'].post.security[0].bearerAuth").exists()
                .jsonPath("$.paths['/api/v1/bookings/me'].get.security[0].bearerAuth").exists();
    }

    @Test
    void swaggerUiIsServed() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }
}
