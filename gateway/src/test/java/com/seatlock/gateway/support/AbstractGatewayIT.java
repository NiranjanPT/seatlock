package com.seatlock.gateway.support;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Base class for the gateway ITs: the whole gateway on a random port, real Redis, WireMock backends. All subclasses
 * share one cached Spring context. Before each test the backends are reset and Redis is flushed, so no test inherits
 * another's rate-limit buckets.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, BackendStubs.class})
public abstract class AbstractGatewayIT {

    @Value("${local.server.port}")
    protected int port;

    @Autowired
    private ReactiveStringRedisTemplate redis;

    protected WebTestClient client;

    @BeforeEach
    void resetBackendsAndRateLimits() {
        BackendStubs.reset();
        redis.execute(connection -> connection.serverCommands().flushAll()).blockLast(Duration.ofSeconds(5));
        client = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(15))
                .build();
    }

    protected String baseUrl() {
        return "http://localhost:" + port;
    }
}
