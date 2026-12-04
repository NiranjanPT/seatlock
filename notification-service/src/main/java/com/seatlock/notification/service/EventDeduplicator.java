package com.seatlock.notification.service;

import com.seatlock.notification.config.NotificationProperties;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Makes the consumer idempotent. Kafka delivers at-least-once (and the booking outbox can publish an event twice), so
 * the same {@code eventId} can arrive again; it must not send a second email. notification-service has no database,
 * so the record of handled events lives in Redis:
 * <pre>
 *  notification:event:{eventId} = PROCESSING   SET NX, short TTL (60 s)   "I am sending this one"
 *                               = SENT         after the email went out, long TTL (7 days)
 *  (deleted)                                   if sending failed, so a retry can claim it again
 * </pre>
 *
 * <b>Guarantee: at-least-once email, almost always exactly once.</b> If the consumer crashes after the SMTP server
 * accepted the email but before {@code SENT} is written, the claim expires and the redelivered event sends the email
 * again: a rare duplicate. The alternative (mark first, send after) would instead lose the email in that crash, and
 * losing a ticket confirmation is worse than sending it twice.
 */
@Component
public class EventDeduplicator {

    /** What a claim attempt found. */
    public enum Claim {
        /** Ours to handle now. */
        CLAIMED,
        /** Already handled: skip. */
        ALREADY_SENT,
        /** Someone else is handling it (or crashed while doing so): try again later. */
        IN_PROGRESS
    }

    static final String KEY_PREFIX = "notification:event:";
    static final String PROCESSING = "PROCESSING";
    static final String SENT = "SENT";

    /** Deletes the key only while it still says PROCESSING (never a SENT marker). */
    private static final RedisScript<Long> RELEASE_CLAIM = RedisScript.of(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final NotificationProperties.Dedup properties;

    public EventDeduplicator(StringRedisTemplate redis, NotificationProperties properties) {
        this.redis = redis;
        this.properties = properties.dedup();
    }

    public Claim claim(UUID eventId) {
        String key = key(eventId);
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(key, PROCESSING, properties.processingTtl()))) {
            return Claim.CLAIMED;
        }
        String state = redis.opsForValue().get(key);
        if (SENT.equals(state)) {
            return Claim.ALREADY_SENT;
        }
        // PROCESSING, or the key expired between the two calls: let the retry decide
        return Claim.IN_PROGRESS;
    }

    public void markSent(UUID eventId) {
        redis.opsForValue().set(key(eventId), SENT, properties.sentTtl());
    }

    /** Gives a claim back after a failed send, so the next attempt can claim it. */
    public void releaseClaim(UUID eventId) {
        redis.execute(RELEASE_CLAIM, List.of(key(eventId)), PROCESSING);
    }

    static String key(UUID eventId) {
        return KEY_PREFIX + eventId;
    }
}
