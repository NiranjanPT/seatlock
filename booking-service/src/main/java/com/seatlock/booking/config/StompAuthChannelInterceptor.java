package com.seatlock.booking.config;

import com.seatlock.common.security.jwt.AccessTokenClaims;
import com.seatlock.common.security.jwt.InvalidTokenException;
import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;

/**
 * Security for the STOMP endpoint: runs on every frame a client sends, before Spring routes it.
 *
 * <ul>
 *   <li><b>CONNECT</b> must carry {@code Authorization: Bearer <access token>} as a STOMP header. It is verified with
 *       common's {@link JwtService}, the same code as the REST filter (CLAUDE.md decision 6). Browsers cannot set
 *       headers on the WebSocket upgrade request, so the token travels in the CONNECT frame instead, and the
 *       {@code /ws} handshake itself is open in {@link SecurityConfig}. No token or a bad one → ERROR frame and the
 *       connection is closed. On success the user becomes the session's principal; Spring remembers it for the
 *       session's later frames.</li>
 *   <li><b>SUBSCRIBE</b> only to {@code /topic/shows/{showId}/seats}, and only while the CONNECT token is still valid
 *       (a client whose token expired reconnects with a fresh one).</li>
 *   <li><b>SEND</b> is always refused. There are no client-to-server messages in SeatLock, and the simple broker would
 *       otherwise relay a client's SEND to {@code /topic/...} to every subscriber: anyone could fake seat updates.</li>
 *   <li>UNSUBSCRIBE and DISCONNECT are always allowed; every other command is refused.</li>
 * </ul>
 *
 * <p>Seat updates carry no personal data, so any signed-in user may watch any show.
 */
@Component
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(StompAuthChannelInterceptor.class);

    private static final String BEARER_PREFIX = "Bearer ";

    /** Session attribute: when the CONNECT token expires. */
    static final String TOKEN_EXPIRES_AT = "seatlock.tokenExpiresAt";

    /** The only destination clients may subscribe to. Lower-case UUIDs, exactly as the server publishes them. */
    private static final Pattern SEAT_TOPIC =
            Pattern.compile("^/topic/shows/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/seats$");

    private final JwtService jwtService;
    private final Clock clock;

    public StompAuthChannelInterceptor(JwtService jwtService, Clock clock) {
        this.jwtService = jwtService;
        this.clock = clock;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;   // heart-beats
        }
        switch (accessor.getCommand()) {
            case CONNECT, STOMP -> authenticate(accessor);
            case SUBSCRIBE -> authorizeSubscribe(accessor);
            case UNSUBSCRIBE, DISCONNECT -> {
                // always fine
            }
            case SEND -> throw new StompAccessDeniedException("Clients cannot send messages");
            default -> throw new StompAccessDeniedException("Unsupported STOMP command " + accessor.getCommand());
        }
        return message;
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            throw new StompAccessDeniedException("Unauthorized");
        }
        AccessTokenClaims claims;
        try {
            claims = jwtService.parseAccessToken(header.substring(BEARER_PREFIX.length()).trim());
        } catch (InvalidTokenException e) {
            // The reason is useful for debugging but is never sent to the client
            log.debug("Rejected STOMP CONNECT: {}", e.getMessage());
            throw new StompAccessDeniedException("Unauthorized");
        }
        AuthenticatedUser principal =
                new AuthenticatedUser(claims.userId(), claims.email(), claims.name(), claims.role());
        accessor.setUser(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, List.of(new SimpleGrantedAuthority(claims.role().authority()))));
        Map<String, Object> session = accessor.getSessionAttributes();
        if (session != null) {
            session.put(TOKEN_EXPIRES_AT, claims.expiresAt());
        }
    }

    private void authorizeSubscribe(StompHeaderAccessor accessor) {
        Map<String, Object> session = accessor.getSessionAttributes();
        Object expiresAt = session == null ? null : session.get(TOKEN_EXPIRES_AT);
        if (accessor.getUser() == null || !(expiresAt instanceof Instant expiry)) {
            throw new StompAccessDeniedException("Unauthorized");
        }
        if (!clock.instant().isBefore(expiry)) {
            throw new StompAccessDeniedException("Access token expired; reconnect with a new one");
        }
        String destination = accessor.getDestination();
        if (destination == null || !SEAT_TOPIC.matcher(destination).matches()) {
            throw new StompAccessDeniedException("Forbidden destination");
        }
    }
}
