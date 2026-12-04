package com.seatlock.booking;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * Booking Service entry point: seat maps, seat holds and (from P5) checkout.
 *
 * <p>{@code UserDetailsServiceAutoConfiguration} is excluded: callers authenticate with JWTs issued by auth-service,
 * so Boot's fallback in-memory user (and the generated password it logs) is never wanted.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class BookingServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(BookingServiceApplication.class, args);
    }
}
