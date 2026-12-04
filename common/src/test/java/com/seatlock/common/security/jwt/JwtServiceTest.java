package com.seatlock.common.security.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.common.security.Role;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String SECRET = "test-only-secret-that-is-at-least-32-bytes-long";
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(15);
    private static final UUID USER_ID = UUID.fromString("0193a5c0-0000-7000-8000-000000000001");

    private final JwtService jwtService = serviceAt(NOW);

    @Test
    void createdTokenRoundTripsAllClaims() {
        String token = jwtService.createAccessToken(USER_ID, "asha@example.com", "Asha", Role.ADMIN);

        AccessTokenClaims claims = jwtService.parseAccessToken(token);

        assertThat(claims.userId()).isEqualTo(USER_ID);
        assertThat(claims.email()).isEqualTo("asha@example.com");
        assertThat(claims.name()).isEqualTo("Asha");
        assertThat(claims.role()).isEqualTo(Role.ADMIN);
        assertThat(claims.tokenId()).isNotBlank();
        assertThat(claims.issuedAt()).isEqualTo(NOW);
        assertThat(claims.expiresAt()).isEqualTo(NOW.plus(TTL));
    }

    @Test
    void headerDeclaresHs256() {
        String token = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        String header = decode(token.split("\\.")[0]);

        assertThat(header).contains("\"alg\":\"HS256\"").contains("\"typ\":\"JWT\"");
    }

    @Test
    void tokenIsStillAcceptedWithinTheClockSkew() {
        String token = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        JwtService later = serviceAt(NOW.plus(TTL).plus(JwtService.CLOCK_SKEW));

        assertThat(later.parseAccessToken(token).userId()).isEqualTo(USER_ID);
    }

    @Test
    void expiredTokenIsRejected() {
        String token = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        JwtService later = serviceAt(NOW.plus(TTL).plus(JwtService.CLOCK_SKEW).plusSeconds(1));

        assertThatThrownBy(() -> later.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void tamperedPayloadIsRejected() {
        String token = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);
        String[] parts = token.split("\\.");
        // Same signature, but the payload now claims ADMIN
        String forgedPayload = encode(decode(parts[1]).replace("\"USER\"", "\"ADMIN\""));
        String forged = parts[0] + "." + forgedPayload + "." + parts[2];

        assertThatThrownBy(() -> jwtService.parseAccessToken(forged))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("signature");
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() {
        JwtService other = new JwtService(
                "a-completely-different-secret-of-32-bytes!!", "seatlock", TTL, Clock.fixed(NOW, ZoneOffset.UTC));
        String token = other.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        assertThatThrownBy(() -> jwtService.parseAccessToken(token)).isInstanceOf(InvalidTokenException.class);
    }

    @Test
    void tokenFromAnotherIssuerIsRejected() {
        JwtService other = new JwtService(SECRET, "someone-else", TTL, Clock.fixed(NOW, ZoneOffset.UTC));
        String token = other.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        assertThatThrownBy(() -> jwtService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("issuer");
    }

    @Test
    void unsignedAlgNoneTokenIsRejected() {
        String header = encode("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String payload = encode("{\"sub\":\"" + USER_ID + "\",\"iss\":\"seatlock\",\"role\":\"ADMIN\","
                + "\"exp\":" + NOW.plusSeconds(600).getEpochSecond() + "}");
        String unsigned = header + "." + payload + ".";

        assertThatThrownBy(() -> jwtService.parseAccessToken(unsigned)).isInstanceOf(InvalidTokenException.class);
    }

    @Test
    void garbageAndEmptyInputAreRejected() {
        assertThatThrownBy(() -> jwtService.parseAccessToken("not-a-jwt")).isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> jwtService.parseAccessToken("")).isInstanceOf(InvalidTokenException.class);
        assertThatThrownBy(() -> jwtService.parseAccessToken(null)).isInstanceOf(InvalidTokenException.class);
    }

    @Test
    void secretShorterThan256BitsIsRejectedAtConstruction() {
        assertThatThrownBy(() -> new JwtService("too-short", "seatlock", TTL, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("JWT_SECRET");
        assertThatThrownBy(() -> new JwtService(null, "seatlock", TTL, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void eachTokenHasAUniqueId() {
        String first = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);
        String second = jwtService.createAccessToken(USER_ID, "a@example.com", "A", Role.USER);

        assertThat(jwtService.parseAccessToken(first).tokenId())
                .isNotEqualTo(jwtService.parseAccessToken(second).tokenId());
    }

    private static JwtService serviceAt(Instant instant) {
        return new JwtService(SECRET, "seatlock", TTL, Clock.fixed(instant, ZoneOffset.UTC));
    }

    private static String decode(String base64Url) {
        return new String(Base64.getUrlDecoder().decode(base64Url), StandardCharsets.UTF_8);
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
