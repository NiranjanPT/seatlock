package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TicketCodesTest {

    @Test
    void codesAreGroupedCrockfordBase32WithoutAmbiguousLetters() {
        for (int i = 0; i < 1_000; i++) {
            String code = TicketCodes.next();
            assertThat(code).hasSize(19).matches(TicketCodes.PATTERN).doesNotContain("I", "L", "O", "U");
        }
    }

    @Test
    void codesDoNotRepeat() {
        Set<String> codes = new HashSet<>();
        for (int i = 0; i < 100_000; i++) {
            codes.add(TicketCodes.next());
        }
        assertThat(codes).hasSize(100_000);
    }
}
