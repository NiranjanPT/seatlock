package com.seatlock.gateway.support;

import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

/** Access tokens for tests, signed like auth-service signs them (secret from application-test.yml). */
public final class TestTokens {

    public static final String SECRET = "test-only-jwt-secret-0123456789-abcdefghij";
    private static final String ISSUER = "seatlock";
    private static final Duration TTL = Duration.ofMinutes(15);

    private static final JwtService VALID = new JwtService(SECRET, ISSUER, TTL, Clock.systemUTC());

    private TestTokens() {
    }

    public static String user(UUID userId) {
        return VALID.createAccessToken(userId, "user@example.test", "Test User", Role.USER);
    }

    public static String admin(UUID userId) {
        return VALID.createAccessToken(userId, "admin@example.test", "Test Admin", Role.ADMIN);
    }

    /** Issued two hours ago with a 15-minute lifetime. */
    public static String expired() {
        Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(2)), ZoneOffset.UTC);
        return new JwtService(SECRET, ISSUER, TTL, past).createAccessToken(UUID.randomUUID(), "x@example.test", "X",
                Role.USER);
    }

    /** Signed with a different secret: what an attacker without JWT_SECRET could produce. */
    public static String forged() {
        return new JwtService("attacker-secret-attacker-secret-0123456789", ISSUER, TTL, Clock.systemUTC())
                .createAccessToken(UUID.randomUUID(), "x@example.test", "X", Role.ADMIN);
    }

    public static String wrongIssuer() {
        return new JwtService(SECRET, "someone-else", TTL, Clock.systemUTC())
                .createAccessToken(UUID.randomUUID(), "x@example.test", "X", Role.USER);
    }

    public static String bearer(String token) {
        return "Bearer " + token;
    }
}
