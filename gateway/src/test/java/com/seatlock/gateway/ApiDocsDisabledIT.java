package com.seatlock.gateway;

import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * {@code SPRINGDOC_ENABLED=false} (AWS): no Swagger UI, no OpenAPI document and no /api-docs routes, so the API is not
 * advertised. Own context, started with the environment variable as a command-line argument.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, args = "--SPRINGDOC_ENABLED=false")
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, BackendStubs.class})
class ApiDocsDisabledIT {

    @Value("${local.server.port}")
    int port;

    WebTestClient client;

    @BeforeEach
    void setUp() {
        BackendStubs.reset();
        client = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/swagger-ui.html", "/swagger-ui/index.html", "/v3/api-docs", "/v3/api-docs/swagger-config",
            "/api-docs/auth", "/api-docs/catalog", "/api-docs/booking"})
    void docsAreGone(String path) {
        client.get().uri(path).exchange().expectStatus().isNotFound();
    }
}
