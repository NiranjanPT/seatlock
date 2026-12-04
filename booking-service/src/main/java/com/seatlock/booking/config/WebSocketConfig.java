package com.seatlock.booking.config;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

/**
 * Live seat updates: STOMP over a plain WebSocket at {@code /ws}.
 *
 * <ul>
 *   <li><b>No SockJS:</b> every browser SeatLock targets speaks WebSocket, and the frontend uses
 *       {@code @stomp/stompjs} on a native socket. SockJS would only add HTTP-polling fallbacks to secure and test.</li>
 *   <li><b>Simple in-memory broker</b> for {@code /topic}: each replica delivers only to its own connected clients.
 *       Replicas are connected through Redis pub/sub instead of a full STOMP broker relay (RabbitMQ/ActiveMQ): see
 *       {@code SeatEventPublisher} and {@code SeatEventBroadcaster}.</li>
 *   <li><b>No application destinations</b> ({@code /app}): clients only subscribe; {@link StompAuthChannelInterceptor}
 *       refuses every SEND.</li>
 *   <li><b>Heart-beats</b> both ways, so dead connections are noticed and idle ones are not cut by proxies.</li>
 *   <li><b>Transport limits</b> protect memory from abusive or slow clients (below).</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    /** Largest frame a client may send. Clients only send CONNECT/SUBSCRIBE, which are well under 1 KB. */
    static final int MESSAGE_SIZE_LIMIT = 8 * 1024;
    /** A send to one client that takes longer than this … */
    static final int SEND_TIME_LIMIT_MS = 10_000;
    /** … or more than this much data queued for one client (a slow consumer) closes that session. */
    static final int SEND_BUFFER_SIZE_LIMIT = 512 * 1024;

    private final WebSocketProperties properties;
    private final StompAuthChannelInterceptor authInterceptor;
    private final TaskScheduler brokerTaskScheduler;

    /**
     * @param brokerTaskScheduler Spring's own {@code messageBrokerTaskScheduler}, which sends the heart-beats. It is
     *                            defined by the configuration this class customises, hence {@code @Lazy} (as in the
     *                            Spring reference docs) to avoid a circular dependency.
     */
    public WebSocketConfig(WebSocketProperties properties, StompAuthChannelInterceptor authInterceptor,
            @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler brokerTaskScheduler) {
        this.properties = properties;
        this.authInterceptor = authInterceptor;
        this.brokerTaskScheduler = brokerTaskScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                // Origin check on the upgrade request: other sites cannot open a socket from a user's browser
                .setAllowedOrigins(properties.allowedOrigins().toArray(String[]::new));
        registry.setErrorHandler(new StompErrorHandler());
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        long heartbeatMs = properties.heartbeat().toMillis();
        registry.enableSimpleBroker("/topic")
                .setHeartbeatValue(new long[] {heartbeatMs, heartbeatMs})
                .setTaskScheduler(brokerTaskScheduler);
        // Messages to one client leave in the order they were published (HELD before RELEASED, never the reverse).
        // Without this, the outbound thread pool may reorder two quick updates for the same session.
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(MESSAGE_SIZE_LIMIT)
                .setSendTimeLimit(SEND_TIME_LIMIT_MS)
                .setSendBufferSizeLimit(SEND_BUFFER_SIZE_LIMIT);
    }
}
