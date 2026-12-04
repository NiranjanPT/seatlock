package com.seatlock.auth.service;

import java.time.Duration;

/**
 * What a successful login or refresh hands back to the client.
 *
 * @param accessToken     short-lived JWT, sent as {@code Authorization: Bearer ...}
 * @param refreshToken    long-lived opaque token, only ever sent to {@code /auth/refresh} and {@code /auth/logout};
 *                        this is the only moment its raw value exists outside the client
 * @param accessTokenTtl  lifetime of the access token
 * @param refreshTokenTtl lifetime of the refresh token
 */
public record TokenPair(String accessToken, String refreshToken, Duration accessTokenTtl, Duration refreshTokenTtl) {
}
