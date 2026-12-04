package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.service.LiveUpdateMetrics;
import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.stomp.StompSession;

/**
 * Who may connect to {@code /ws}, and what a connected client may do. Real WebSocket connections through Tomcat and
 * the whole Spring STOMP stack.
 */
class WebSocketAuthIT extends AbstractIntegrationTest {

    @Autowired
    LiveUpdateMetrics liveMetrics;

    @Value("${seatlock.jwt.secret}")
    String jwtSecret;

    private final StompTestClient stomp = new StompTestClient();
    private final UUID alice = UUID.randomUUID();

    @AfterEach
    void closeClient() {
        stomp.close();
    }

    /** CONNECT is refused with an ERROR frame and the connection never opens. */
    private void assertConnectRefused(String token) throws InterruptedException {
        int sessionsBefore = liveMetrics.activeSessions();
        StompTestClient.Recorder recorder = new StompTestClient.Recorder();
        CompletableFuture<StompSession> connecting = stomp.connectAsync(port, token, recorder);

        assertThat(recorder.nextErrorMessage()).isEqualTo("Unauthorized");
        assertThatThrownBy(() -> connecting.get(StompTestClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                .isNotNull();
        assertThat(liveMetrics.activeSessions()).isEqualTo(sessionsBefore);
    }

    @Test
    void connectWithoutATokenIsRefused() throws InterruptedException {
        assertConnectRefused(null);
    }

    @Test
    void connectWithAGarbageTokenIsRefused() throws InterruptedException {
        assertConnectRefused("not.a.jwt");
    }

    @Test
    void connectWithAnExpiredTokenIsRefused() throws InterruptedException {
        JwtService yesterday = new JwtService(jwtSecret, "seatlock", Duration.ofMinutes(15),
                Clock.fixed(Instant.now().minus(Duration.ofDays(1)), ZoneOffset.UTC));
        assertConnectRefused(yesterday.createAccessToken(alice, "a@example.com", "A", Role.USER));
    }

    @Test
    void connectWithATokenSignedWithAnotherSecretIsRefused() throws InterruptedException {
        JwtService forger = new JwtService("a-different-secret-that-is-long-enough-012345", "seatlock",
                Duration.ofMinutes(15), Clock.systemUTC());
        assertConnectRefused(forger.createAccessToken(alice, "a@example.com", "A", Role.ADMIN));
    }

    @Test
    void aValidTokenConnectsWithHeartbeatsAndCountsAsASession() {
        int sessionsBefore = liveMetrics.activeSessions();

        try (StompTestClient.Connection connection = stomp.connect(port, tokenFor(alice))) {
            assertThat(connection.session().isConnected()).isTrue();
            // The server sends and expects a heart-beat every 10 s
            assertThat(connection.recorder().connectedHeaders.getHeartbeat()).containsExactly(10_000, 10_000);
            await().atMost(StompTestClient.TIMEOUT)
                    .until(() -> liveMetrics.activeSessions() == sessionsBefore + 1);
        }
        await().atMost(StompTestClient.TIMEOUT).until(() -> liveMetrics.activeSessions() == sessionsBefore);
        assertThat(client.get().uri("/actuator/prometheus").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody())
                .contains("seatlock_websocket_sessions_active");
    }

    @Test
    void aForeignOriginIsRefusedAtTheHandshake() {
        CompletableFuture<StompSession> connecting =
                stomp.connectAsync(port, tokenFor(alice), "http://evil.example", new StompTestClient.Recorder());

        assertThatThrownBy(() -> connecting.get(StompTestClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS))
                .hasStackTraceContaining("403");
    }

    @Test
    void theFrontendOriginIsAllowed() {
        StompTestClient.Recorder recorder = new StompTestClient.Recorder();
        StompSession session = stomp.connectAsync(port, tokenFor(alice), "http://localhost:5173", recorder)
                .orTimeout(StompTestClient.TIMEOUT.toSeconds(), TimeUnit.SECONDS).join();

        assertThat(session.isConnected()).isTrue();
        session.disconnect();
    }

    @Test
    void subscribingToAnyOtherDestinationIsRefusedAndClosesTheSession() throws InterruptedException {
        StompTestClient.Connection connection = stomp.connect(port, tokenFor(alice));

        connection.session().subscribe("/topic/shows", new org.springframework.messaging.simp.stomp
                .StompSessionHandlerAdapter() { });

        assertThat(connection.recorder().nextErrorMessage()).isEqualTo("Forbidden destination");
        await().atMost(StompTestClient.TIMEOUT).until(() -> !connection.session().isConnected());
    }

    /** A client cannot fake seat updates: its SEND to a seat topic is refused and nobody receives it. */
    @Test
    void aClientCannotPublishToASeatTopic() throws InterruptedException {
        UUID showId = UUID.randomUUID();
        try (StompTestClient.Connection watcher = stomp.connect(port, tokenFor(UUID.randomUUID()))) {
            BlockingQueue<Map<String, Object>> updates = subscribe(watcher, seatTopic(showId));
            StompTestClient.Connection attacker = stomp.connect(port, tokenFor(alice));

            attacker.session().send(seatTopic(showId),
                    ("{\"showId\":\"" + showId + "\",\"seatIds\":[\"A1\"],\"status\":\"BOOKED\"}").getBytes());

            assertThat(attacker.recorder().nextErrorMessage()).isEqualTo("Clients cannot send messages");
            assertThat(updates.poll(1, TimeUnit.SECONDS)).isNull();
        }
    }
}
