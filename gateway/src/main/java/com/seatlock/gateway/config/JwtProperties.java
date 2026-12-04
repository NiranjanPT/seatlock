package com.seatlock.gateway.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.jwt.*}: what the gateway needs to <em>verify</em> access tokens issued by auth-service, the same
 * values every service uses. {@code @Validated} makes a missing {@code JWT_SECRET} stop startup with a readable message.
 *
 * @param secret         shared HMAC secret from {@code JWT_SECRET} (no default on purpose)
 * @param issuer         required {@code iss} claim ({@code seatlock})
 * @param accessTokenTtl only needed because {@code JwtService} can also issue tokens; the gateway never does
 */
@Validated
@ConfigurationProperties("seatlock.jwt")
public record JwtProperties(
        @NotBlank(message = "must be set through the JWT_SECRET environment variable (at least 32 characters)")
        String secret,
        @NotBlank String issuer,
        @NotNull Duration accessTokenTtl) {

    /** Keeps the secret out of logs and error messages that print this record. */
    @Override
    public String toString() {
        return "JwtProperties[secret=***, issuer=" + issuer + ", accessTokenTtl=" + accessTokenTtl + "]";
    }
}
