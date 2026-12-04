package com.seatlock.booking;

import com.seatlock.booking.api.dto.HoldRequest;
import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.service.SeatLocks;
import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.MessageBuilder;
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

    @Autowired
    protected SeatLocks locks;

    @Autowired
    protected JdbcClient jdbc;

    /** The in-memory STOMP broker: tests ask it how many clients subscribe to a destination. */
    @Autowired
    protected SimpleBrokerMessageHandler stompBroker;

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

    // ---------------------------------------------------------------- holds through the API

    protected RestTestClient.ResponseSpec postHold(UUID userId, UUID showId, String... seatIds) {
        return client.post().uri("/api/v1/shows/{showId}/holds", showId)
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(userId)))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new HoldRequest(List.of(seatIds)))
                .exchange();
    }

    /** Holds the seats and expects success. */
    protected HoldResponse hold(UUID userId, UUID showId, String... seatIds) {
        return postHold(userId, showId, seatIds)
                .expectStatus().isCreated()
                .expectBody(HoldResponse.class).returnResult().getResponseBody();
    }

    // ---------------------------------------------------------------- live updates (STOMP)

    /** The topic a show's seat updates are broadcast to. */
    protected static String seatTopic(UUID showId) {
        return "/topic/shows/" + showId + "/seats";
    }

    /** Subscribes and waits until this application's broker has registered the subscription. */
    protected BlockingQueue<Map<String, Object>> subscribe(StompTestClient.Connection connection, String destination) {
        return connection.subscribe(destination, () -> subscriberCount(stompBroker, destination));
    }

    /** How many subscriptions {@code broker} has for {@code destination}, across all sessions. */
    protected static int subscriberCount(SimpleBrokerMessageHandler broker, String destination) {
        SimpMessageHeaderAccessor headers = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        headers.setDestination(destination);
        return broker.getSubscriptionRegistry()
                .findSubscriptions(MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders()))
                .values().stream().mapToInt(List::size).sum();
    }

    // ---------------------------------------------------------------- reading the database directly

    /** A seat's row in show_seats, read with plain SQL (bypassing JPA and its caches). */
    protected SeatRow seatRow(UUID showId, String seatId) {
        return jdbc.sql("SELECT status, hold_id FROM show_seats WHERE show_id = ? AND seat_id = ?")
                .params(showId, seatId)
                .query((rs, n) -> new SeatRow(rs.getString("status"), rs.getObject("hold_id", UUID.class)))
                .single();
    }

    protected record SeatRow(String status, UUID holdId) {
    }

    protected String holdStatus(UUID holdId) {
        return jdbc.sql("SELECT status FROM seat_holds WHERE id = ?").param(holdId).query(String.class).single();
    }
}
