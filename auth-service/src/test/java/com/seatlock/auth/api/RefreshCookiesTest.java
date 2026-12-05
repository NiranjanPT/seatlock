package com.seatlock.auth.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.config.JwtProperties;
import com.seatlock.auth.config.RefreshCookieProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class RefreshCookiesTest {

    private static final JwtProperties JWT =
            new JwtProperties("x".repeat(32), "seatlock", Duration.ofMinutes(15), Duration.ofDays(7));

    @Test
    void localCookieIsHttpOnlyStrictAndScopedToTheAuthPath() {
        String cookie = new RefreshCookies(JWT, new RefreshCookieProperties(false)).issue("abc");

        assertThat(cookie).startsWith("seatlock_refresh=abc;")
                .contains("Path=/api/v1/auth", "Max-Age=604800", "HttpOnly", "SameSite=Strict")
                .doesNotContain("Secure");
    }

    @Test
    void secureIsAddedWhenConfigured() {
        RefreshCookies cookies = new RefreshCookies(JWT, new RefreshCookieProperties(true));

        assertThat(cookies.issue("abc")).contains("Secure");
        assertThat(cookies.clear()).contains("Secure");
    }

    @Test
    void clearKeepsTheAttributesAndExpiresTheCookieNow() {
        String cookie = new RefreshCookies(JWT, new RefreshCookieProperties(false)).clear();

        assertThat(cookie).startsWith("seatlock_refresh=;")
                .contains("Max-Age=0", "Path=/api/v1/auth", "HttpOnly", "SameSite=Strict");
    }
}
