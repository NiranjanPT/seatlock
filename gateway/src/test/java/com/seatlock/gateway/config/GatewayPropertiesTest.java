package com.seatlock.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.config.GatewayProperties.Bucket;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GatewayPropertiesTest {

    @ParameterizedTest(name = "cost {1} at {0}/s → Retry-After {2}")
    @CsvSource({
            "20, 1, 1", // default: a token every 50 ms, but Retry-After is whole seconds, at least 1
            "1,  6, 6", // auth: 10 per minute
            "2,  1, 1",
            "2,  3, 2", // rounded up
            "1,  2, 2",
    })
    void retryAfterIsCostOverRefillRoundedUp(int replenishRate, int requestedTokens, long expected) {
        assertThat(new Bucket(replenishRate, 100, requestedTokens).retryAfterSeconds()).isEqualTo(expected);
    }

    @Test
    void aBucketSmallerThanOneRequestIsInvalid() {
        assertThat(new Bucket(1, 5, 6).isBurstEnoughForOneRequest()).isFalse();
        assertThat(new Bucket(1, 60, 6).isBurstEnoughForOneRequest()).isTrue();
    }
}
