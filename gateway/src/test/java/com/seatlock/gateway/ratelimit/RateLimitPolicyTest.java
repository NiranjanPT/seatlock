package com.seatlock.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;

class RateLimitPolicyTest {

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            "POST,   /api/v1/auth/login,              AUTH",
            "POST,   /api/v1/auth/register,           AUTH",
            "POST,   /api/v1/auth/refresh,            DEFAULT",
            "GET,    /api/v1/auth/login,              DEFAULT",
            "POST,   /api/v1/shows/7c1e/holds,        BOOKING_WRITES",
            "POST,   /api/v1/bookings,                BOOKING_WRITES",
            "DELETE, /api/v1/shows/7c1e/holds/h1,     DEFAULT",
            "GET,    /api/v1/shows/7c1e/holds/h1,     DEFAULT",
            "POST,   /api/v1/bookings/b1/cancel,      DEFAULT",
            "GET,    /api/v1/movies,                  DEFAULT",
            "GET,    /ws,                             DEFAULT",
    })
    void picksThePolicyByMethodAndPath(String method, String path, RateLimitPolicy expected) {
        assertThat(RateLimitPolicy.forRequest(HttpMethod.valueOf(method), path)).isEqualTo(expected);
    }

    @Test
    void keyIsTheUserWhenKnownOtherwiseTheIpAndAlwaysPrefixedByThePolicy() {
        assertThat(RateLimitPolicy.BOOKING_WRITES.key("u-1", "10.0.0.1")).isEqualTo("booking-writes:user:u-1");
        assertThat(RateLimitPolicy.AUTH.key(null, "10.0.0.1")).isEqualTo("auth:ip:10.0.0.1");
        assertThat(RateLimitPolicy.DEFAULT.key("u-1", "10.0.0.1")).isEqualTo("default:user:u-1");
        assertThat(RateLimitPolicy.DEFAULT.key(null, "10.0.0.1")).isNotEqualTo(RateLimitPolicy.AUTH.key(null, "10.0.0.1"));
    }

    @Test
    void loginAndRegisterAreAlwaysChargedToTheIpEvenForAKnownUser() {
        assertThat(RateLimitPolicy.AUTH.key("u-1", "10.0.0.1"))
                .isEqualTo(RateLimitPolicy.AUTH.key("u-2", "10.0.0.1"))
                .isEqualTo("auth:ip:10.0.0.1");
    }
}
