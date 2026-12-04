package com.seatlock.booking.service;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

/**
 * Live-update metrics, scraped from {@code /actuator/prometheus}:
 * <ul>
 *   <li>{@code seatlock_websocket_sessions_active}: STOMP sessions on <em>this</em> replica that passed CONNECT
 *       authentication. Per replica, so in Grafana use {@code sum()} across replicas.</li>
 * </ul>
 *
 * <p>Sessions are tracked as a set of ids rather than a counter: Spring may publish a disconnect event twice for one
 * session (client DISCONNECT frame, then the socket closing), and a counter would then drift below zero.
 */
@Component
public class LiveUpdateMetrics {

    private final Set<String> sessions = ConcurrentHashMap.newKeySet();

    public LiveUpdateMetrics(MeterRegistry registry) {
        Gauge.builder("seatlock.websocket.sessions.active", sessions, Set::size)
                .description("Authenticated STOMP WebSocket sessions on this instance")
                .register(registry);
    }

    /** Published after the server sent CONNECTED, i.e. only for sessions that passed authentication. */
    @EventListener
    void onConnected(SessionConnectedEvent event) {
        String sessionId = SimpMessageHeaderAccessor.getSessionId(event.getMessage().getHeaders());
        if (sessionId != null) {
            sessions.add(sessionId);
        }
    }

    @EventListener
    void onDisconnected(SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }

    /** Current number of authenticated sessions on this instance. */
    public int activeSessions() {
        return sessions.size();
    }
}
