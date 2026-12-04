package com.seatlock.booking.service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * The Redis half of double-booking prevention: one lock key per seat, {@code seat:{showId}:{seatId}}, whose value is
 * the holdId (CLAUDE.md decision 3) and which expires on its own after the hold TTL.
 *
 * <p>Both operations are <b>Lua scripts</b>, because each one must look at several keys and then act on all of them as
 * a single atomic step. Redis runs a script to completion before serving any other command, so no other request can
 * slip in between the check and the write:
 * <ul>
 *   <li>{@code acquire-seats.lua}: if any seat is already locked, set nothing; otherwise lock every seat. A multi-seat
 *       hold can therefore never end up half-locked, and there is no "lock some, then undo" path.</li>
 *   <li>{@code release-seats.lua}: delete a key only if its value is still this holdId (compare-and-delete), so a
 *       late release can never free a lock that has since been taken by another hold.</li>
 * </ul>
 *
 * <p><b>Key format:</b> the show id is wrapped in literal braces, e.g. {@code seat:{0193...}:A7}. In Redis Cluster
 * that is a <em>hash tag</em>: only the part inside the braces decides the key's slot, so all seats of a show live in
 * one slot and a multi-key script over them is allowed. On a single Redis node the braces change nothing.
 *
 * <p><b>Circuit breaker:</b> both scripts run through {@link RedisGuard}. While Redis is failing, the breaker opens and
 * these methods throw at once instead of waiting for the client timeout on every call.
 */
@Component
public class SeatLocks {

    private static final Logger log = LoggerFactory.getLogger(SeatLocks.class);

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static final RedisScript<List<String>> ACQUIRE =
            (RedisScript) RedisScript.of(new ClassPathResource("redis/acquire-seats.lua"), List.class);
    private static final RedisScript<Long> RELEASE =
            RedisScript.of(new ClassPathResource("redis/release-seats.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final RedisGuard guard;

    public SeatLocks(StringRedisTemplate redis, RedisGuard guard) {
        this.redis = redis;
        this.guard = guard;
    }

    /** The lock key of one seat of a show. */
    public static String key(UUID showId, String seatId) {
        return "seat:{" + showId + "}:" + seatId;
    }

    /**
     * Locks every seat for {@code holdId}, or none of them.
     *
     * @return the seats that are already locked by another hold (and nothing was locked), or an empty list if every
     *         seat is now locked for {@code holdId}
     * @throws DataAccessException Redis is unreachable, timed out, or skipped because its circuit breaker is open
     */
    public List<String> acquireAll(UUID showId, List<String> seatIds, UUID holdId, Duration ttl) {
        Map<String, String> seatByKey = keys(showId, seatIds);
        List<String> takenKeys = guard.call(() -> redis.execute(ACQUIRE, List.copyOf(seatByKey.keySet()),
                holdId.toString(), String.valueOf(ttl.toSeconds())));
        if (takenKeys == null) {
            return List.of();
        }
        return takenKeys.stream().map(seatByKey::get).toList();
    }

    /**
     * Deletes the seats' locks that still belong to {@code holdId}.
     *
     * @return how many locks were deleted
     * @throws DataAccessException Redis is unreachable, timed out, or skipped because its circuit breaker is open
     */
    public long releaseAll(UUID showId, List<String> seatIds, UUID holdId) {
        Long released = guard.call(() ->
                redis.execute(RELEASE, List.copyOf(keys(showId, seatIds).keySet()), holdId.toString()));
        return released == null ? 0 : released;
    }

    /**
     * {@link #releaseAll} that never fails: used after the database has already been updated. If Redis is down the
     * keys simply expire at the end of their TTL, and the database (the source of truth) is already correct.
     */
    public void releaseQuietly(UUID showId, List<String> seatIds, UUID holdId) {
        try {
            releaseAll(showId, seatIds, holdId);
        } catch (DataAccessException e) {
            log.warn("Could not delete the Redis locks of hold {}; they expire on their own: {}", holdId,
                    e.getMessage());
        }
    }

    /** The current value (a holdId) of a seat's lock, or null. For diagnostics and tests. */
    public String holderOf(UUID showId, String seatId) {
        return redis.opsForValue().get(key(showId, seatId));
    }

    private static Map<String, String> keys(UUID showId, List<String> seatIds) {
        Map<String, String> seatByKey = new LinkedHashMap<>();
        seatIds.forEach(seatId -> seatByKey.put(key(showId, seatId), seatId));
        return seatByKey;
    }
}
