package com.seatlock.booking;

import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Base class for integration tests: the full application on a random port, real infrastructure from
 * {@link TestcontainersConfiguration}, and a {@link RestTestClient} that sends real HTTP requests through the whole
 * stack, security filters included. catalog-service is replaced by a WireMock stub ({@link CatalogStub}).
 *
 * <p>All subclasses share the same configuration, so Spring's test-context cache reuses one application context (and
 * one set of containers) across IT classes. Tests stay independent by using their own random show and user ids, never
 * by cleaning tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, CatalogStubConfiguration.class})
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @LocalServerPort
    protected int port;

    @Autowired
    protected JwtService jwtService;

    /** catalog-service stand-in: {@code catalog.newShow()} stubs a fresh show and returns it. */
    @Autowired
    protected CatalogStub catalog;

    protected RestTestClient client;

    @BeforeEach
    void setUpClient() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    /** A signed access token for {@code userId} with role USER, exactly as auth-service would issue it. */
    protected String tokenFor(UUID userId) {
        return jwtService.createAccessToken(userId, "user-" + userId + "@example.com", "Test User", Role.USER);
    }

    protected static String bearer(String token) {
        return "Bearer " + token;
    }
}
