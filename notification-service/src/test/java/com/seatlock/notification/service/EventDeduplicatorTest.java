package com.seatlock.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.seatlock.notification.config.NotificationProperties;
import java.time.Duration;
import java.time.ZoneId;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class EventDeduplicatorTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final UUID eventId = UUID.randomUUID();
    private final String key = "notification:event:" + eventId;
    private EventDeduplicator deduplicator;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
        NotificationProperties properties = new NotificationProperties(
                new NotificationProperties.Mail("SeatLock <no-reply@seatlock.local>", ZoneId.of("Asia/Kolkata")),
                new NotificationProperties.Retry(3, Duration.ofSeconds(1), 2.0, Duration.ofSeconds(10)),
                new NotificationProperties.InProgress(Duration.ofSeconds(20), 4),
                new NotificationProperties.Dedup(Duration.ofSeconds(60), Duration.ofDays(7)), (short) 1);
        deduplicator = new EventDeduplicator(redis, properties);
    }

    @Test
    void theFirstClaimWinsWithAShortTtl() {
        when(values.setIfAbsent(key, "PROCESSING", Duration.ofSeconds(60))).thenReturn(true);

        assertThat(deduplicator.claim(eventId)).isEqualTo(EventDeduplicator.Claim.CLAIMED);
    }

    @Test
    void aSentEventIsADuplicateAndAClaimedOneIsInProgress() {
        when(values.setIfAbsent(any(), any(), any(Duration.class))).thenReturn(false);
        when(values.get(key)).thenReturn("SENT", "PROCESSING");

        assertThat(deduplicator.claim(eventId)).isEqualTo(EventDeduplicator.Claim.ALREADY_SENT);
        assertThat(deduplicator.claim(eventId)).isEqualTo(EventDeduplicator.Claim.IN_PROGRESS);
    }

    @Test
    void sentIsRememberedForAWeekAndAClaimIsGivenBackOnlyIfStillProcessing() {
        deduplicator.markSent(eventId);
        deduplicator.releaseClaim(eventId);

        verify(values).set(key, "SENT", Duration.ofDays(7));
        verify(redis).execute(any(RedisScript.class), anyList(), eq("PROCESSING"));
    }
}
