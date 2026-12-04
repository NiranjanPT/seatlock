package com.seatlock.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static com.seatlock.gateway.support.BackendStubs.BOOKING;
import static com.seatlock.gateway.support.BackendStubs.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;

/**
 * The aggregated Swagger UI: /swagger-ui.html at the gateway lists auth, catalog and booking, whose OpenAPI documents
 * are fetched through public /api-docs/{service} routes from each service's /v3/api-docs.
 */
class ApiDocsIT extends AbstractGatewayIT {

    @ParameterizedTest
    @ValueSource(strings = {AUTH, CATALOG, BOOKING})
    void eachServicesDocumentIsServedWithoutATokenFromItsV3ApiDocs(String service) {
        BackendStubs.server(service).stubFor(get(urlEqualTo("/v3/api-docs"))
                .willReturn(okJson("{\"openapi\":\"3.1.0\",\"info\":{\"title\":\"" + service + "\"}}")));

        client.get().uri("/api-docs/" + service)
                .exchange()
                .expectStatus().isOk()
                // Same secure headers as every other route
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectBody()
                .jsonPath("$.info.title").isEqualTo(service);

        assertThat(BackendStubs.requests(service)).singleElement()
                .satisfies(request -> assertThat(request.getUrl()).isEqualTo("/v3/api-docs"));
    }

    @Test
    void swaggerUiListsTheThreeServices() {
        client.get().uri("/swagger-ui.html")
                .exchange()
                .expectStatus().is3xxRedirection()
                .expectHeader().value(HttpHeaders.LOCATION, location -> assertThat(location).contains("/swagger-ui/"));

        client.get().uri("/v3/api-docs/swagger-config")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                // springdoc sorts the list by name
                .jsonPath("$.urls[*].name").isEqualTo(List.of("auth", "booking", "catalog"))
                .jsonPath("$.urls[*].url").isEqualTo(List.of("/api-docs/auth", "/api-docs/booking", "/api-docs/catalog"));
        assertThat(BackendStubs.totalRequests()).as("the UI itself is served by the gateway").isZero();
    }

    @Test
    void theUiPageItselfLoads() {
        client.get().uri("/swagger-ui/index.html").exchange().expectStatus().isOk();
    }
}
