package com.seatlock.common.security.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.seatlock.common.security.Role;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.List;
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
    // ---------------------------------------------------------------- hand-made tokens: algorithm confusion, claims

    /** A 64-byte secret, long enough for HS512 too, and a service that verifies with it. */
    private static final String LONG_SECRET = "a-64-byte-test-secret-long-enough-for-hs512-0123456789-abcdefghij";
    private final JwtService longSecretService =
            new JwtService(LONG_SECRET, "seatlock", TTL, Clock.fixed(NOW, ZoneOffset.UTC));

    /** Claims exactly like the ones auth-service issues, as a builder so a test can change or drop one. */
    private static JWTClaimsSet.Builder validClaims() {
        return new JWTClaimsSet.Builder()
                .subject(USER_ID.toString())
                .issuer("seatlock")
                .issueTime(Date.from(NOW))
                .expirationTime(Date.from(NOW.plus(TTL)))
                .jwtID(UUID.randomUUID().toString())
                .claim(JwtClaimNames.EMAIL, "a@example.com")
                .claim(JwtClaimNames.NAME, "A")
                .claim(JwtClaimNames.ROLE, "USER");
    }

    private static String sign(JWSAlgorithm algorithm, String secret, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader(algorithm), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    @Test
    void handMadeTokenWithValidClaimsIsAccepted() throws Exception {
        // Guards the helpers below: a rejection there is caused by the one claim the test changed
        assertThat(longSecretService.parseAccessToken(sign(JWSAlgorithm.HS256, LONG_SECRET, validClaims().build()))
                .userId()).isEqualTo(USER_ID);
    }

    /** Signed correctly with the shared secret, but with another HMAC algorithm: still refused, HS256 is pinned. */
    @Test
    void sameSecretWithAnotherHmacAlgorithmIsRejected() throws Exception {
        for (JWSAlgorithm algorithm : List.of(JWSAlgorithm.HS384, JWSAlgorithm.HS512)) {
            String token = sign(algorithm, LONG_SECRET, validClaims().build());

            assertThatThrownBy(() -> longSecretService.parseAccessToken(token))
                    .as(algorithm.getName())
                    .isInstanceOf(InvalidTokenException.class)
                    .hasMessageContaining("not HS256");
        }
    }

    /**
     * The classic algorithm-confusion attack: the header says RS256 (public-key), the "signature" is an HMAC. A library
     * that picked the verifier from the header could be fooled; we refuse anything but HS256 before verifying.
     */
    @Test
    void asymmetricAlgorithmHeaderIsRejected() throws Exception {
        String hs256 = sign(JWSAlgorithm.HS256, LONG_SECRET, validClaims().build());
        String[] parts = hs256.split("\\.");
        String token = encode("{\"alg\":\"RS256\",\"typ\":\"JWT\"}") + "." + parts[1] + "." + parts[2];

        assertThatThrownBy(() -> longSecretService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .hasMessageContaining("not HS256");
    }

    @Test
    void everyRequiredClaimMustBePresent() throws Exception {
        List<String> required = List.of("exp", "sub", JwtClaimNames.ROLE, "jti", JwtClaimNames.EMAIL,
                JwtClaimNames.NAME);
        for (String claim : required) {
            JWTClaimsSet.Builder builder = validClaims();
            builder.claim(claim, null); // null removes the claim
            String token = sign(JWSAlgorithm.HS256, LONG_SECRET, builder.build());

            assertThatThrownBy(() -> longSecretService.parseAccessToken(token))
                    .as("without " + claim)
                    .isInstanceOf(InvalidTokenException.class);
        }
    }

    @Test
    void unknownRoleAndMalformedSubjectAreRejected() throws Exception {
        String superUser = sign(JWSAlgorithm.HS256, LONG_SECRET, validClaims().claim(JwtClaimNames.ROLE, "ROOT").build());
        String badSubject = sign(JWSAlgorithm.HS256, LONG_SECRET, validClaims().subject("not-a-uuid").build());

        assertThatThrownBy(() -> longSecretService.parseAccessToken(superUser))
                .isInstanceOf(InvalidTokenException.class).hasMessageContaining("malformed");
        assertThatThrownBy(() -> longSecretService.parseAccessToken(badSubject))
                .isInstanceOf(InvalidTokenException.class).hasMessageContaining("malformed");
    }

    @Test
    void tokenNotYetValidIsRejected() throws Exception {
        String token = sign(JWSAlgorithm.HS256, LONG_SECRET,
                validClaims().notBeforeTime(Date.from(NOW.plus(JwtService.CLOCK_SKEW).plusSeconds(1))).build());

        assertThatThrownBy(() -> longSecretService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class).hasMessageContaining("not valid before");
    }

    @Test
    void tokenIssuedInTheFutureIsRejectedButClockSkewIsTolerated() throws Exception {
        String future = sign(JWSAlgorithm.HS256, LONG_SECRET,
                validClaims().issueTime(Date.from(NOW.plus(JwtService.CLOCK_SKEW).plusSeconds(1))).build());
        String slightlyAhead = sign(JWSAlgorithm.HS256, LONG_SECRET,
                validClaims().issueTime(Date.from(NOW.plus(JwtService.CLOCK_SKEW))).build());

        assertThatThrownBy(() -> longSecretService.parseAccessToken(future))
                .isInstanceOf(InvalidTokenException.class).hasMessageContaining("future");
        assertThat(longSecretService.parseAccessToken(slightlyAhead).userId()).isEqualTo(USER_ID);
    }

    @Test
    void errorMessagesNeverQuoteTokenContent() throws Exception {
        String injected = "seatlock\nINFO forged log line";
        String token = sign(JWSAlgorithm.HS256, LONG_SECRET, validClaims().issuer(injected).build());

        assertThatThrownBy(() -> longSecretService.parseAccessToken(token))
                .isInstanceOf(InvalidTokenException.class)
                .message().doesNotContain("forged");
    }
}
