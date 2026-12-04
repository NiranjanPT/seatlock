package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.service.SeatLocks;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

/** The two Lua scripts against a real Redis: all-or-nothing acquire and compare-and-delete release. */
class SeatLocksIT extends AbstractIntegrationTest {

    private static final Duration TTL = Duration.ofMinutes(5);

    @Autowired
    SeatLocks locks;

    @Autowired
    StringRedisTemplate redis;

    private final UUID showId = UUID.randomUUID();

    @Test
    void acquireLocksEverySeatWithTheHoldIdAndATtl() {
        UUID holdId = UUID.randomUUID();

        List<String> taken = locks.acquireAll(showId, List.of("A1", "A2", "A3"), holdId, TTL);

        assertThat(taken).isEmpty();
        for (String seat : List.of("A1", "A2", "A3")) {
            assertThat(locks.holderOf(showId, seat)).isEqualTo(holdId.toString());
            assertThat(redis.getExpire(SeatLocks.key(showId, seat))).isBetween(290L, 300L);
        }
    }

    @Test
    void anOverlappingRequestLocksNothingAndReportsTheTakenSeats() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        locks.acquireAll(showId, List.of("A1", "A2"), first, TTL);

        List<String> taken = locks.acquireAll(showId, List.of("A2", "A3", "A1"), second, TTL);

        assertThat(taken).containsExactly("A2", "A1");
        // A3 was free, but the script set nothing: no partial hold
        assertThat(locks.holderOf(showId, "A3")).isNull();
        assertThat(locks.holderOf(showId, "A1")).isEqualTo(first.toString());
    }

    @Test
    void releaseDeletesOnlyTheLocksThatStillBelongToTheHold() {
        UUID mine = UUID.randomUUID();
        UUID theirs = UUID.randomUUID();
        locks.acquireAll(showId, List.of("A1", "A2"), mine, TTL);
        // Simulate: my A2 lock expired and another hold took the seat
        redis.opsForValue().set(SeatLocks.key(showId, "A2"), theirs.toString());

        long released = locks.releaseAll(showId, List.of("A1", "A2"), mine);

        assertThat(released).isEqualTo(1);
        assertThat(locks.holderOf(showId, "A1")).isNull();
        assertThat(locks.holderOf(showId, "A2")).isEqualTo(theirs.toString());
    }
}
