package com.seatlock.auth.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code seatlock.auth.refresh-token.*}: refresh-token rotation settings (see
 * {@link com.seatlock.auth.service.TokenService}).
 *
 * @param reuseGrace how long after a rotation the <em>old</em> token is still accepted, once, without being treated as
 *                   reuse (the OAuth "reuse interval"). It covers a browser that reloads while its refresh is in flight
 *                   and so sends the old cookie again: about one round trip, ~300 ms from India to Sydney. Default
 *                   10 s; {@code 0s} turns the grace off (every reuse revokes the family, the pre-P16 behaviour).
 */
@ConfigurationProperties("seatlock.auth.refresh-token")
public record RefreshTokenProperties(@DefaultValue("10s") Duration reuseGrace) {

    /** The longest grace we accept: a window this size already weakens theft detection for that long. */
    public static final Duration MAX_REUSE_GRACE = Duration.ofMinutes(1);

    public RefreshTokenProperties {
        if (reuseGrace.isNegative() || reuseGrace.compareTo(MAX_REUSE_GRACE) > 0) {
            throw new IllegalArgumentException(
                    "seatlock.auth.refresh-token.reuse-grace must be between 0s and " + MAX_REUSE_GRACE.toSeconds()
                            + "s, was " + reuseGrace);
        }
    }
}
