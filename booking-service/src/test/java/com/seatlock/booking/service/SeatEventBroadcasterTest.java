package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.seatlock.booking.api.dto.SeatUpdateMessage;
import com.seatlock.booking.domain.SeatEventType;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.messaging.simp.SimpMessageSendingOperations;
import tools.jackson.databind.json.JsonMapper;

/** From a Redis message to the right STOMP topic; garbage on the channel is dropped. */
class SeatEventBroadcasterTest {

    private final SimpMessageSendingOperations stomp = mock(SimpMessageSendingOperations.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final SeatEventBroadcaster broadcaster =
            new SeatEventBroadcaster(stomp, JsonMapper.builder().build(), new LiveUpdateMetrics(registry));

    private void receive(String body) {
        broadcaster.onMessage(new DefaultMessage("seat-events".getBytes(StandardCharsets.UTF_8),
                body.getBytes(StandardCharsets.UTF_8)), null);
    }

    @Test
    void anUpdateGoesToItsShowsSeatTopic() {
        UUID showId = UUID.randomUUID();
        UUID holdId = UUID.randomUUID();

        receive("""
                {"eventId":"%s","showId":"%s","seatIds":["A1"],"status":"RELEASED","holdId":"%s",
                 "heldUntil":null,"occurredAt":"2026-12-04T10:00:00Z"}""".formatted(UUID.randomUUID(), showId, holdId));

        ArgumentCaptor<SeatUpdateMessage> sent = ArgumentCaptor.forClass(SeatUpdateMessage.class);
        verify(stomp).convertAndSend(org.mockito.ArgumentMatchers.eq("/topic/shows/" + showId + "/seats"),
                sent.capture());
        assertThat(sent.getValue().status()).isEqualTo(SeatEventType.RELEASED);
        assertThat(sent.getValue().seatIds()).isEqualTo(List.of("A1"));
        assertThat(registry.get("seatlock.seat.events.broadcast").counter().count()).isEqualTo(1);
    }

    /** Unknown fields are not passed on: only SeatUpdateMessage's own fields reach browsers. */
    @Test
    void extraFieldsAreNotForwarded() {
        UUID showId = UUID.randomUUID();

        receive("""
                {"showId":"%s","seatIds":["A1"],"status":"HELD","userEmail":"alice@example.com"}""".formatted(showId));

        ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
        verify(stomp).convertAndSend(anyString(), sent.capture());
        assertThat(sent.getValue()).isInstanceOf(SeatUpdateMessage.class);
        assertThat(sent.getValue().toString()).doesNotContain("alice");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "{\"seatIds\":[\"A1\"],\"status\":\"HELD\"}",
            "{\"showId\":\"x\",\"seatIds\":[\"A1\"],\"status\":\"HELD\"}",
            "{\"showId\":\"7f9c2b1e-1d2a-4c3b-9e8f-0a1b2c3d4e5f\",\"seatIds\":[\"A1\"],\"status\":\"STOLEN\"}",
            "{\"showId\":\"7f9c2b1e-1d2a-4c3b-9e8f-0a1b2c3d4e5f\",\"status\":\"HELD\"}"})
    void malformedMessagesAreDroppedAndCounted(String body) {
        receive(body);

        verify(stomp, never()).convertAndSend(anyString(), any(Object.class));
        assertThat(registry.get("seatlock.seat.events.malformed").counter().count()).isEqualTo(1);
    }
}
