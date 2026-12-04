package com.seatlock.common.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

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
}
