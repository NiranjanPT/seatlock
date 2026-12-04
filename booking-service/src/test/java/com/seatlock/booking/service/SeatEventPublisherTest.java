package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.SeatStatusChanged;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** What goes onto the Redis channel, and that a Redis failure never escapes. */
class SeatEventPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final SeatEventPublisher publisher = new SeatEventPublisher(redis, json, new LiveUpdateMetrics(registry),
            new RedisGuard(CircuitBreaker.ofDefaults("redis")));

    private final UUID userId = UUID.randomUUID();
    private final SeatHold hold = new SeatHold(UUID.randomUUID(), userId, UUID.randomUUID(), List.of("A1", "A2"),
            new BigDecimal("300.00"), NOW.plusSeconds(300));

    private Map<String, Object> publishedJson() {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(SeatEventPublisher.CHANNEL), body.capture());
        return json.readValue(body.getValue(), new TypeReference<>() { });
    }

    @Test
    void aHeldEventIsPublishedWithExactlyThePublicFields() {
        SeatStatusChanged event = SeatStatusChanged.held(hold, NOW);

        publisher.onSeatStatusChanged(event);

        Map<String, Object> body = publishedJson();
        assertThat(body).containsOnlyKeys("eventId", "showId", "seatIds", "status", "holdId", "heldUntil",
                "occurredAt");
        assertThat(body).containsEntry("eventId", event.eventId().toString())
                .containsEntry("showId", hold.getShowId().toString())
                .containsEntry("seatIds", List.of("A1", "A2"))
                .containsEntry("status", "HELD")
                .containsEntry("holdId", hold.getId().toString())
                .containsEntry("heldUntil", "2026-12-04T10:05:00Z")
                .containsEntry("occurredAt", "2026-12-04T10:00:00Z");
        // No personal data: the user id appears nowhere in the message
        assertThat(body.toString()).doesNotContain(userId.toString());
        assertThat(registry.get("seatlock.seat.events.published").tag("status", "held").counter().count())
                .isEqualTo(1);
    }

    @Test
    void releasedAndExpiredCarryOnlyTheFreedSeatsAndNoHeldUntil() {
        publisher.onSeatStatusChanged(SeatStatusChanged.expired(hold, List.of("A2"), NOW));

        Map<String, Object> body = publishedJson();
        assertThat(body).containsEntry("status", "EXPIRED").containsEntry("seatIds", List.of("A2"));
        assertThat(body.get("heldUntil")).isNull();
    }

    /** The P5 hook: checkout's convert transaction publishes SeatStatusChanged.booked(...). */
    @Test
    void bookedIsPublishedLikeAnyOtherChange() {
        publisher.onSeatStatusChanged(SeatStatusChanged.booked(hold.getShowId(), hold.getSeatIds(), hold.getId(), NOW));

        assertThat(publishedJson()).containsEntry("status", "BOOKED").containsEntry("seatIds", List.of("A1", "A2"));
        assertThat(registry.get("seatlock.seat.events.published").tag("status", "booked").counter().count())
                .isEqualTo(1);
    }

    /** The hold has already committed: its request must still succeed when Redis is down. */
    @Test
    void aRedisFailureIsLoggedAndCountedButNeverThrown() {
        when(redis.convertAndSend(anyString(), anyString()))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        assertThatCode(() -> publisher.onSeatStatusChanged(SeatStatusChanged.held(hold, NOW)))
                .doesNotThrowAnyException();

        assertThat(registry.get("seatlock.seat.events.publish.failures").counter().count()).isEqualTo(1);
        assertThat(registry.get("seatlock.seat.events.published").tag("status", "held").counter().count())
                .isZero();
    }
}
