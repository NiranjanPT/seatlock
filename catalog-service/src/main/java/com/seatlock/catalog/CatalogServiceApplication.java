package com.seatlock.catalog;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Catalog Service entry point: movies, theatres, screens, seat layouts and shows.
 *
 * <p>{@code UserDetailsServiceAutoConfiguration} is excluded: callers authenticate with JWTs issued by auth-service,
 * so Boot's fallback in-memory user (and the generated password it logs) is never wanted.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class CatalogServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(CatalogServiceApplication.class, args);
    }
}
