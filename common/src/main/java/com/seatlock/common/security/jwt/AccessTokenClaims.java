package com.seatlock.common.security.jwt;

import com.seatlock.common.security.Role;
import java.time.Instant;
import java.util.UUID;

/**
 * The verified contents of an access token. Only {@link JwtService#parseAccessToken(String)} creates one, so holding
 * an instance means the signature, issuer and expiry have already been checked, and that every field except
 * {@code issuedAt} is present.
 *
 * @param userId    the {@code sub} claim: the user's id in auth-service
 * @param email     the user's email at the time the token was issued
 * @param name      the user's display name at the time the token was issued
 * @param role      USER or ADMIN
 * @param tokenId   the {@code jti} claim: unique per token (useful in logs)
 * @param issuedAt  the {@code iat} claim
 * @param expiresAt the {@code exp} claim
 */
public record AccessTokenClaims(
        UUID userId, String email, String name, Role role, String tokenId, Instant issuedAt, Instant expiresAt) {
}
