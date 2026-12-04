package com.seatlock.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.TestcontainersConfiguration;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.reactive.socket.WebSocketMessage;
import org.springframework.web.reactive.socket.client.ReactorNettyWebSocketClient;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

/**
 * The {@code /ws} WebSocket upgrade is proxied to booking without a gateway token check (browsers cannot set headers
 * on the handshake; booking authenticates the STOMP CONNECT frame). A Reactor Netty echo server stands in for booking
 * and records the handshake headers it received.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class WebSocketProxyIT {

    private static final AtomicReference<HttpHeaders> handshake = new AtomicReference<>();
    private static DisposableServer booking;

    @DynamicPropertySource
    static void bookingIsAWebSocketEchoServer(DynamicPropertyRegistry registry) {
        booking = HttpServer.create().port(0)
                .route(routes -> routes.ws("/ws", (in, out) -> {
                    HttpHeaders copy = new HttpHeaders();
                    in.headers().forEach(entry -> copy.add(entry.getKey(), entry.getValue()));
                    handshake.set(copy);
                    return out.sendString(in.receive().asString().map(text -> "echo:" + text));
                }))
                .bindNow();
        registry.add("seatlock.gateway.routes.booking-service-url", () -> "http://localhost:" + booking.port());
    }

    @AfterAll
    static void stop() {
        booking.disposeNow();
    }

    @Value("${local.server.port}")
    private int port;

    @BeforeEach
    void reset() {
        handshake.set(null);
    }

    @Test
    void upgradeIsProxiedWithoutATokenAndMessagesFlowBothWays() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ORIGIN, "http://localhost:5173");
        headers.set("X-Correlation-Id", "ws-handshake-1");
        headers.set("X-User-Id", "spoofed");
        AtomicReference<String> reply = new AtomicReference<>();

        new ReactorNettyWebSocketClient()
                .execute(URI.create("ws://localhost:" + port + "/ws"), headers, session -> session
                        .send(Mono.just(session.textMessage("CONNECT")))
                        .thenMany(session.receive().take(1).map(WebSocketMessage::getPayloadAsText))
                        .doOnNext(reply::set)
                        .then())
                .block(Duration.ofSeconds(10));

        assertThat(reply.get()).isEqualTo("echo:CONNECT");
        HttpHeaders received = handshake.get();
        assertThat(received.getFirst(HttpHeaders.ORIGIN)).as("booking still checks the origin")
                .isEqualTo("http://localhost:5173");
        assertThat(received.getFirst("X-Correlation-Id")).isEqualTo("ws-handshake-1");
        assertThat(received.containsHeader("X-User-Id")).as("spoofed identity stripped").isFalse();
    }

    @Test
    void handshakeFromAnUnknownOriginIsRefusedByCors() {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.ORIGIN, "https://evil.example");

        Mono<Void> attempt = new ReactorNettyWebSocketClient()
                .execute(URI.create("ws://localhost:" + port + "/ws"), headers, session -> session.close());

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> attempt.block(Duration.ofSeconds(10))))
                .hasMessageContaining("403");
        assertThat(handshake.get()).as("booking never saw the handshake").isNull();
    }
}
