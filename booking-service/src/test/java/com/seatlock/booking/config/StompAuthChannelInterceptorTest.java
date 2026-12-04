package com.seatlock.booking.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

/** Which STOMP frames get through, without a server: the frames are built by hand and passed to preSend. */
class StompAuthChannelInterceptorTest {

    private static final String SECRET = "unit-test-jwt-secret-0123456789-0123456789";
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final JwtService jwtService = new JwtService(SECRET, "seatlock", Duration.ofMinutes(15), clock);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(jwtService, clock);

    private final Map<String, Object> session = new HashMap<>();
    private final UUID userId = UUID.randomUUID();
    private final String seatTopic = "/topic/shows/" + UUID.randomUUID() + "/seats";

    private Message<byte[]> frame(StompCommand command, Consumer<StompHeaderAccessor> setup) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId("session-1");
        accessor.setSessionAttributes(session);
        setup.accept(accessor);
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private Message<byte[]> connect(String authorization) {
        return frame(StompCommand.CONNECT, a -> {
            if (authorization != null) {
                a.setNativeHeader("Authorization", authorization);
            }
        });
    }

    private Message<?> send(Message<byte[]> message) {
        return interceptor.preSend(message, null);
    }

    private Principal connectedUser() {
        Message<?> connected = send(connect("Bearer " + validToken()));
        return MessageHeaderAccessor.getAccessor(connected, StompHeaderAccessor.class).getUser();
    }

    private String validToken() {
        return jwtService.createAccessToken(userId, "alice@example.com", "Alice", Role.USER);
    }

    private Message<byte[]> subscribe(Principal user, String destination) {
        return frame(StompCommand.SUBSCRIBE, a -> {
            a.setUser(user);
            a.setDestination(destination);
            a.setSubscriptionId("sub-0");
        });
    }

    // ---------------------------------------------------------------- CONNECT

    @Test
    void connectWithAValidTokenMakesTheUserTheSessionPrincipal() {
        Principal user = connectedUser();

        assertThat(user).isInstanceOfSatisfying(UsernamePasswordAuthenticationToken.class, auth -> {
            assertThat(auth.isAuthenticated()).isTrue();
            assertThat(auth.getPrincipal()).isInstanceOfSatisfying(AuthenticatedUser.class,
                    principal -> assertThat(principal.id()).isEqualTo(userId));
            assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_USER");
        });
        assertThat(session.get(StompAuthChannelInterceptor.TOKEN_EXPIRES_AT)).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void connectWithoutATokenIsRefused() {
        assertThatThrownBy(() -> send(connect(null)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessage("Unauthorized");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer", "Bearer not-a-jwt", "Basic dXNlcjpwYXNz", "Token abc"})
    void connectWithAMalformedHeaderIsRefused(String header) {
        assertThatThrownBy(() -> send(connect(header))).isInstanceOf(StompAccessDeniedException.class);
    }

    @Test
    void connectWithATokenSignedWithAnotherSecretIsRefused() {
        JwtService forger = new JwtService("another-secret-that-is-long-enough-0123456789", "seatlock",
                Duration.ofMinutes(15), clock);
        String forged = forger.createAccessToken(userId, "alice@example.com", "Alice", Role.ADMIN);

        assertThatThrownBy(() -> send(connect("Bearer " + forged)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessage("Unauthorized");
    }

    @Test
    void connectWithAnExpiredTokenIsRefused() {
        JwtService yesterday = new JwtService(SECRET, "seatlock", Duration.ofMinutes(15),
                Clock.fixed(NOW.minus(Duration.ofDays(1)), ZoneOffset.UTC));
        String expired = yesterday.createAccessToken(userId, "alice@example.com", "Alice", Role.USER);

        assertThatThrownBy(() -> send(connect("Bearer " + expired)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessage("Unauthorized");
    }

    // ---------------------------------------------------------------- SUBSCRIBE

    @Test
    void anAuthenticatedSessionMaySubscribeToAShowsSeatTopic() {
        Principal user = connectedUser();
        Message<byte[]> subscribe = subscribe(user, seatTopic);

        assertThat(send(subscribe)).isSameAs(subscribe);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/topic/shows/not-a-uuid/seats",
            "/topic/shows/1-1-1-1-1/seats",
            "/topic/shows",
            "/topic/**",
            "/topic/shows/7f9c2b1e-1d2a-4c3b-9e8f-0a1b2c3d4e5f/seats/extra",
            "/topic/shows/7F9C2B1E-1D2A-4C3B-9E8F-0A1B2C3D4E5F/seats",
            "/user/queue/errors",
            "/app/anything"})
    void otherDestinationsAreForbidden(String destination) {
        Principal user = connectedUser();

        assertThatThrownBy(() -> send(subscribe(user, destination)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessage("Forbidden destination");
    }

    @Test
    void subscribingWithoutConnectingFirstIsRefused() {
        assertThatThrownBy(() -> send(subscribe(null, seatTopic)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessage("Unauthorized");
    }

    @Test
    void subscribingAfterTheConnectTokenExpiredIsRefused() {
        Principal user = connectedUser();
        session.put(StompAuthChannelInterceptor.TOKEN_EXPIRES_AT, NOW);   // expires exactly now

        assertThatThrownBy(() -> send(subscribe(user, seatTopic)))
                .isInstanceOf(StompAccessDeniedException.class).hasMessageContaining("expired");
    }

    // ---------------------------------------------------------------- other commands

    @Test
    void clientsCanNeverSend() {
        Principal user = connectedUser();
        Message<byte[]> sendFrame = frame(StompCommand.SEND, a -> {
            a.setUser(user);
            a.setDestination(seatTopic);
        });

        assertThatThrownBy(() -> send(sendFrame)).isInstanceOf(StompAccessDeniedException.class);
    }

    @Test
    void unsubscribeAndDisconnectAlwaysPass() {
        for (StompCommand command : List.of(StompCommand.UNSUBSCRIBE, StompCommand.DISCONNECT)) {
            Message<byte[]> message = frame(command, a -> { });
            assertThat(send(message)).isSameAs(message);
        }
    }

    @Test
    void transactionFramesAreRefused() {
        Principal user = connectedUser();
        Message<byte[]> begin = frame(StompCommand.BEGIN, a -> a.setUser(user));

        assertThatThrownBy(() -> send(begin)).isInstanceOf(StompAccessDeniedException.class);
    }
}
