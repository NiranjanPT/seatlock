package com.seatlock.catalog;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real infrastructure in Docker for integration tests, using the same images as docker-compose.yml, so tests run
 * against the production engines and versions rather than in-memory imitations.
 *
 * <p>{@code @ServiceConnection} makes Spring Boot configure the DataSource from the container's URL and credentials.
 * Spring starts the container before the beans that need it and stops it with the application context.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7-alpine3.24");
    }

    /** Redis has no dedicated Testcontainers module; {@code name = "redis"} tells Boot what the container is. */
    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:8.12.0-alpine3.23").withExposedPorts(6379);
    }
}
