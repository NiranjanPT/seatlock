package com.seatlock.booking.service;

import com.seatlock.booking.api.dto.SeatUpdateMessage;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Step 2 of a live update, on <b>every</b> replica: receives seat updates from the Redis channel
 * {@value SeatEventPublisher#CHANNEL} and hands them to this instance's STOMP broker, which sends them to the clients
 * connected here that subscribe to {@code /topic/shows/{showId}/seats}.
 *
 * <p>The replica that made a change receives it back through Redis like everyone else, and that is the only way
 * updates reach local clients: one path, so no duplicates and no "did I send this already?" logic. The price is that
 * while Redis is down nobody gets live updates; clients re-load the seat map when they reconnect.
 *
 * <p>The message is parsed and re-serialised rather than passed through as text, so only the known fields of
 * {@link SeatUpdateMessage} ever reach a browser, whatever else is published on the channel. Malformed messages are
 * logged, counted and dropped.
 */
@Component
public class SeatEventBroadcaster implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(SeatEventBroadcaster.class);

    private final SimpMessageSendingOperations stomp;
    private final JsonMapper jsonMapper;
    private final LiveUpdateMetrics metrics;

    public SeatEventBroadcaster(SimpMessageSendingOperations stomp, JsonMapper jsonMapper, LiveUpdateMetrics metrics) {
        this.stomp = stomp;
        this.jsonMapper = jsonMapper;
        this.metrics = metrics;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        SeatUpdateMessage update;
        try {
            update = jsonMapper.readValue(message.getBody(), SeatUpdateMessage.class);
            if (update.showId() == null || update.status() == null || update.seatIds() == null) {
                throw new IllegalArgumentException("showId, status and seatIds are required");
            }
        } catch (RuntimeException e) {
            log.warn("Dropped a malformed seat update from Redis ({}): {}", e.getMessage(),
                    abbreviate(new String(message.getBody(), StandardCharsets.UTF_8)));
            metrics.seatEventMalformed();
            return;
        }
        stomp.convertAndSend(update.destination(), update);
        metrics.seatEventBroadcast();
    }

    private static String abbreviate(String text) {
        return text.length() <= 200 ? text : text.substring(0, 200) + "…";
    }
}
