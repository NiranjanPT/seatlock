package com.seatlock.auth.api.dto;

import com.seatlock.auth.service.TokenPair;

/**
 * Tokens returned by login and refresh. The field meanings follow OAuth 2.0 (RFC 6749 §5.1); the names are camelCase
 * like the rest of the API.
 *
 * @param accessToken      JWT to send as {@code Authorization: Bearer ...}
 * @param refreshToken     opaque token for {@code /auth/refresh} and {@code /auth/logout}; single use
 * @param tokenType        always {@code Bearer}
 * @param expiresIn        access token lifetime in seconds
 * @param refreshExpiresIn refresh token lifetime in seconds
 */
public record TokenResponse(
        String accessToken, String refreshToken, String tokenType, long expiresIn, long refreshExpiresIn) {

    public static TokenResponse from(TokenPair pair) {
        return new TokenResponse(pair.accessToken(), pair.refreshToken(), "Bearer",
                pair.accessTokenTtl().toSeconds(), pair.refreshTokenTtl().toSeconds());
    }
}
