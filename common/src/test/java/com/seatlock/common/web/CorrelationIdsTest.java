package com.seatlock.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CorrelationIdsTest {

    @Test
    void newIdIsAValidUuid() {
        String id = CorrelationIds.newId();

        // UUID.fromString throws if the format is wrong
        assertThat(UUID.fromString(id).toString()).isEqualTo(id);
    }

    @Test
    void newIdIsUniqueEachCall() {
        assertThat(CorrelationIds.newId()).isNotEqualTo(CorrelationIds.newId());
    }

    @Test
    void headerNameMatchesTheProjectConvention() {
        assertThat(CorrelationIds.HEADER).isEqualTo("X-Correlation-Id");
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "smoke-1733300000-checkout", "A.b_C-9", "0193a2c4-7d1e-7f00-8000-000000000001"})
    void validIdsAreKept(String id) {
        assertThat(CorrelationIds.isValid(id)).isTrue();
        assertThat(CorrelationIds.sanitize(id)).isEqualTo(id);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"has space", "line\nbreak", "quote\"", "brace{}", "ümlaut", "semi;colon"})
    void invalidIdsAreReplacedWithANewUuid(String id) {
        assertThat(CorrelationIds.isValid(id)).isFalse();
        String sanitized = CorrelationIds.sanitize(id);
        assertThat(UUID.fromString(sanitized).toString()).isEqualTo(sanitized);
    }

    @Test
    void lengthLimitIs100Characters() {
        assertThat(CorrelationIds.isValid("a".repeat(100))).isTrue();
        assertThat(CorrelationIds.isValid("a".repeat(101))).isFalse();
    }
}
