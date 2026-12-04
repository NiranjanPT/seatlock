package com.seatlock.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Gateway entry point: the single public door to SeatLock (Spring Cloud Gateway, WebFlux variant).
 *
 * <p>It routes {@code /api/v1/**} and {@code /ws} to auth, catalog and booking, validates the JWT, adds trusted
 * {@code X-User-*} headers, rate-limits through Redis, answers CORS, limits body sizes, adds security headers and gives
 * every request a correlation id. The services still re-validate the JWT themselves (defence in depth).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
