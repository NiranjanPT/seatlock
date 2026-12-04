package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SeatLocksTest {

    @Test
    void keyWrapsTheShowIdInAClusterHashTag() {
        UUID showId = UUID.fromString("0193f4c2-0000-7000-8000-000000000001");

        assertThat(SeatLocks.key(showId, "A7")).isEqualTo("seat:{0193f4c2-0000-7000-8000-000000000001}:A7");
    }
}
