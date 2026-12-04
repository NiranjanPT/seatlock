package com.seatlock.auth;

import com.seatlock.auth.api.dto.LoginRequest;
import com.seatlock.auth.api.dto.RegisterRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Base class for integration tests: the full application on a random port, a Testcontainers PostgreSQL, and a
 * {@link RestTestClient} that sends real HTTP requests through the whole stack (security filters included).
 *
 * <p>All subclasses share the same configuration, so Spring's test-context cache reuses one application context,
 * and therefore one database container, across every IT class. Tests stay independent by using unique emails rather
 * than by cleaning tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final String PASSWORD = "correct-horse-battery";

    @LocalServerPort
    protected int port;

    protected RestTestClient client;

    @BeforeEach
    void setUpClient() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    /** A fresh email for each test, so tests never collide in the shared database. */
    protected static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }

    protected void register(String name, String email, String password) {
        client.post().uri("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RegisterRequest(name, email, password))
                .exchange()
                .expectStatus().isCreated();
    }

    protected TokenResponse login(String email, String password) {
        return client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, password))
                .exchange()
                .expectStatus().isOk()
                .expectBody(TokenResponse.class)
                .returnResult()
                .getResponseBody();
    }

    /** Registers a new user with {@link #PASSWORD} and logs in. */
    protected TokenResponse registerAndLogin(String email) {
        register("Test User", email, PASSWORD);
        return login(email, PASSWORD);
    }
}
