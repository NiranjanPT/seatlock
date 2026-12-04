package com.seatlock.booking.service;

import com.seatlock.booking.domain.SeatEventType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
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
 *   <li>{@code seatlock_seat_events_published_total{status}}: seat updates this replica published to Redis.</li>
 *   <li>{@code seatlock_seat_events_publish_failures_total}: updates that could not be published (Redis down).
 *       Anything above zero means live clients missed updates.</li>
 *   <li>{@code seatlock_seat_events_broadcast_total}: updates received from Redis and sent to this replica's
 *       clients. Every replica broadcasts every update, so this is about published × replicas.</li>
 *   <li>{@code seatlock_seat_events_malformed_total}: messages on the channel that were not valid updates.</li>
 * </ul>
 *
 * <p>Sessions are tracked as a set of ids rather than a counter: Spring may publish a disconnect event twice for one
 * session (client DISCONNECT frame, then the socket closing), and a counter would then drift below zero.
 */
@Component
public class LiveUpdateMetrics {

    private final Set<String> sessions = ConcurrentHashMap.newKeySet();
    private final MeterRegistry registry;
    private final Counter publishFailures;
    private final Counter broadcasts;
    private final Counter malformed;

    public LiveUpdateMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("seatlock.websocket.sessions.active", sessions, Set::size)
                .description("Authenticated STOMP WebSocket sessions on this instance")
                .register(registry);
        // Register every series up front, so dashboards show 0 instead of "no data" before the first event
        for (SeatEventType type : SeatEventType.values()) {
            published(type);
        }
        publishFailures = Counter.builder("seatlock.seat.events.publish.failures")
                .description("Seat updates that could not be published to Redis")
                .register(registry);
        broadcasts = Counter.builder("seatlock.seat.events.broadcast")
                .description("Seat updates received from Redis and sent to this instance's WebSocket clients")
                .register(registry);
        malformed = Counter.builder("seatlock.seat.events.malformed")
                .description("Messages on the seat-events channel that were not valid seat updates")
                .register(registry);
    }

    public void seatEventPublished(SeatEventType type) {
        published(type).increment();
    }

    public void seatEventPublishFailed() {
        publishFailures.increment();
    }

    public void seatEventBroadcast() {
        broadcasts.increment();
    }

    public void seatEventMalformed() {
        malformed.increment();
    }

    private Counter published(SeatEventType type) {
        return Counter.builder("seatlock.seat.events.published")
                .description("Seat updates published to Redis, by status")
                .tag("status", type.name().toLowerCase(Locale.ROOT))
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
