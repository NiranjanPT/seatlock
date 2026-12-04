package com.seatlock.common.security.jwt;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.seatlock.common.security.Role;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Objects;
import java.util.UUID;

/**
 * Creates and verifies SeatLock access tokens: HS256-signed JWTs.
 *
 * <p>Why it lives in {@code common}: auth-service signs tokens, and the gateway plus every service verify them with
 * the same shared {@code JWT_SECRET} (CLAUDE.md decision 6, defence in depth). One implementation means one set of
 * rules. It depends only on Nimbus JOSE+JWT, with no Spring, so it works in the reactive gateway and the servlet
 * services alike.
 *
 * <p>Why HS256 (a shared secret) and not RS256 (public/private keys): every verifier is our own service, so the
 * simpler symmetric scheme is enough. The trade-off is that any service holding the secret could also mint tokens.
 * RS256 with a JWKS endpoint would be the next step if third parties had to verify tokens.
 *
 * <p>Instances are immutable and thread-safe; create one per application (e.g. as a Spring bean).
 */
public class JwtService {

    /** HS256 needs a key of at least 256 bits (RFC 7518 §3.2). */
    public static final int MIN_SECRET_BYTES = 32;

    /** Tolerance for small clock differences between the issuing and the verifying machine. */
    static final Duration CLOCK_SKEW = Duration.ofSeconds(30);

    private final JWSSigner signer;
    private final JWSVerifier verifier;
    private final String issuer;
    private final Duration accessTokenTtl;
    private final Clock clock;

    /**
     * @param secret         the shared HMAC secret (from {@code JWT_SECRET}); at least {@value #MIN_SECRET_BYTES} bytes
     * @param issuer         value written to and required in the {@code iss} claim
     * @param accessTokenTtl lifetime of new access tokens (15 minutes in SeatLock)
     * @param clock          time source; tests pass a fixed clock
     * @throws IllegalArgumentException if the secret is missing or too short, so a misconfigured service fails at
     *                                  startup instead of on the first request
     */
    public JwtService(String secret, String issuer, Duration accessTokenTtl, Clock clock) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException(
                    "JWT secret must be at least " + MIN_SECRET_BYTES + " bytes (256 bits) for HS256; set JWT_SECRET");
        }
        if (issuer == null || issuer.isBlank()) {
            throw new IllegalArgumentException("JWT issuer must not be blank");
        }
        if (accessTokenTtl == null || accessTokenTtl.isNegative() || accessTokenTtl.isZero()) {
            throw new IllegalArgumentException("Access token TTL must be positive");
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        try {
            this.signer = new MACSigner(key);
            this.verifier = new MACVerifier(key);
        } catch (JOSEException e) {
            throw new IllegalArgumentException("Invalid JWT secret", e);
        }
        this.issuer = issuer;
        this.accessTokenTtl = accessTokenTtl;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Lifetime of the access tokens this service issues, e.g. to report {@code expires_in} to clients. */
    public Duration accessTokenTtl() {
        return accessTokenTtl;
    }

    /**
     * Issues a signed access token.
     *
     * @return the compact serialization ({@code header.payload.signature})
     */
    public String createAccessToken(UUID userId, String email, String name, Role role) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(role, "role");
        // JWT timestamps have one-second precision; truncate so what we sign is exactly what a verifier reads back.
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);

        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .issuer(issuer)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(accessTokenTtl)))
                .jwtID(UUID.randomUUID().toString())
                .claim(JwtClaimNames.EMAIL, email)
                .claim(JwtClaimNames.NAME, name)
                .claim(JwtClaimNames.ROLE, role.name())
                .build();

        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).type(JOSEObjectType.JWT).build(), claims);
        try {
            jwt.sign(signer);
        } catch (JOSEException e) {
            // Cannot happen with a valid HMAC key (checked in the constructor)
            throw new IllegalStateException("Could not sign JWT", e);
        }
        return jwt.serialize();
    }

    /**
     * Verifies an access token and returns its claims.
     *
     * <p>Checks, in order: it parses as a signed JWT (an unsigned {@code alg: none} token does not), the algorithm
     * is exactly HS256 (so an attacker cannot pick another one, e.g. RS256 with our secret as the "public key"), the
     * signature, the issuer, the time window ({@code exp} required, {@code nbf}, and an {@code iat} that is not in
     * the future, each with {@link #CLOCK_SKEW} of tolerance), and finally that every claim the services rely on is
     * there: {@code sub}, {@code role}, {@code jti}, {@code email} and {@code name} (booking copies the last two into
     * Kafka events, CLAUDE.md decision 5).
     *
     * <p>Exception messages never quote values taken from the token (algorithm name, issuer): they end up in logs,
     * and attacker-chosen text there could forge log lines.
     *
     * @throws InvalidTokenException if any check fails
     */
    public AccessTokenClaims parseAccessToken(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidTokenException("Token is empty");
        }
        SignedJWT jwt;
        JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(token);
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new InvalidTokenException("Token is not a well-formed signed JWT", e);
        }

        if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
            throw new InvalidTokenException("JWT algorithm is not HS256");
        }
        try {
            if (!jwt.verify(verifier)) {
                throw new InvalidTokenException("Invalid JWT signature");
            }
        } catch (JOSEException e) {
            throw new InvalidTokenException("Could not verify JWT signature", e);
        }

        if (!issuer.equals(claims.getIssuer())) {
            throw new InvalidTokenException("JWT issuer is not accepted");
        }
        Instant now = clock.instant();
        Date exp = claims.getExpirationTime();
        if (exp == null) {
            throw new InvalidTokenException("JWT has no expiry");
        }
        if (now.isAfter(exp.toInstant().plus(CLOCK_SKEW))) {
            throw new InvalidTokenException("JWT expired at " + exp.toInstant());
        }
        Date nbf = claims.getNotBeforeTime();
        if (nbf != null && now.isBefore(nbf.toInstant().minus(CLOCK_SKEW))) {
            throw new InvalidTokenException("JWT not valid before " + nbf.toInstant());
        }
        Date iat = claims.getIssueTime();
        if (iat != null && iat.toInstant().isAfter(now.plus(CLOCK_SKEW))) {
            // Our tokens are issued "now": one from the future was made with a wrong clock or by someone else
            throw new InvalidTokenException("JWT issued in the future at " + iat.toInstant());
        }

        return toClaims(claims);
    }

    private static AccessTokenClaims toClaims(JWTClaimsSet claims) {
        try {
            String roleName = claims.getStringClaim(JwtClaimNames.ROLE);
            String email = claims.getStringClaim(JwtClaimNames.EMAIL);
            String name = claims.getStringClaim(JwtClaimNames.NAME);
            if (claims.getSubject() == null || roleName == null || claims.getJWTID() == null
                    || email == null || name == null) {
                throw new InvalidTokenException("JWT is missing one of the sub, role, jti, email or name claims");
            }
            return new AccessTokenClaims(
                    UUID.fromString(claims.getSubject()),
                    email,
                    name,
                    Role.valueOf(roleName),
                    claims.getJWTID(),
                    claims.getIssueTime() == null ? null : claims.getIssueTime().toInstant(),
                    claims.getExpirationTime().toInstant());
        } catch (ParseException | IllegalArgumentException e) {
            // ParseException: a claim has the wrong JSON type; IllegalArgumentException: bad UUID or unknown role
            throw new InvalidTokenException("JWT has malformed claims", e);
        }
    }
}
