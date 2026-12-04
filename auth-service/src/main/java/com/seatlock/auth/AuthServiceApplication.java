package com.seatlock.auth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Auth Service entry point: Users, login, JWT access/refresh tokens.
 *
 * <p>{@code UserDetailsServiceAutoConfiguration} is excluded: users authenticate with our own login endpoint and
 * JWTs, so Boot's fallback in-memory user (with a generated password printed to the log) would only cause confusion.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class AuthServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
