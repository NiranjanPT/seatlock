package com.seatlock.auth.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.jwt.*} settings. {@code @Validated} makes a missing {@code JWT_SECRET} stop the application at
 * startup with a readable message, instead of failing on the first login.
 *
 * @param secret          shared HMAC secret, from the {@code JWT_SECRET} environment variable (no default on purpose)
 * @param issuer          {@code iss} claim written into and required from every access token
 * @param accessTokenTtl  access token lifetime (15 minutes)
 * @param refreshTokenTtl refresh token lifetime (7 days)
 */
@Validated
@ConfigurationProperties("seatlock.jwt")
public record JwtProperties(
        @NotBlank(message = "must be set through the JWT_SECRET environment variable (at least 32 characters)")
        String secret,
        @NotBlank String issuer,
        @NotNull Duration accessTokenTtl,
        @NotNull Duration refreshTokenTtl) {

    /** Keeps the secret out of logs and error messages that print this record. */
    @Override
    public String toString() {
        return "JwtProperties[secret=***, issuer=" + issuer + ", accessTokenTtl=" + accessTokenTtl
                + ", refreshTokenTtl=" + refreshTokenTtl + "]";
    }
}
