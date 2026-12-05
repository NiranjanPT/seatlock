package com.seatlock.auth.api.dto;

import com.seatlock.auth.service.TokenPair;

/**
 * Login/refresh answer for browser clients (web mode). Same fields as {@link TokenResponse} except
 * {@code refreshToken}: that travels only in the {@code HttpOnly} cookie, so page scripts never see it. A separate
 * record rather than a {@code null} field, so the token cannot slip into the body by accident.
 *
 * @param accessToken      JWT to send as {@code Authorization: Bearer ...}; keep it in memory only
 * @param tokenType        always {@code Bearer}
 * @param expiresIn        access token lifetime in seconds
 * @param refreshExpiresIn refresh cookie lifetime in seconds
 */
public record WebTokenResponse(String accessToken, String tokenType, long expiresIn, long refreshExpiresIn) {

    public static WebTokenResponse from(TokenPair pair) {
        return new WebTokenResponse(pair.accessToken(), "Bearer",
                pair.accessTokenTtl().toSeconds(), pair.refreshTokenTtl().toSeconds());
    }
}
