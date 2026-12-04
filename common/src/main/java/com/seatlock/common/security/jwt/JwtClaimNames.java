package com.seatlock.common.security.jwt;

/**
 * Names of the custom claims in a SeatLock access token. Registered claims ({@code sub}, {@code iss}, {@code iat},
 * {@code exp}, {@code jti}) use their standard names. booking-service copies {@link #EMAIL} and {@link #NAME} into
 * Kafka events, so notification-service never has to call auth-service (CLAUDE.md decision 5).
 */
public final class JwtClaimNames {

    public static final String EMAIL = "email";
    public static final String NAME = "name";
    public static final String ROLE = "role";

    private JwtClaimNames() {
        // constants only
    }
}
