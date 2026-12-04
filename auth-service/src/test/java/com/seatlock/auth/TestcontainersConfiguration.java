package com.seatlock.auth;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A real PostgreSQL in Docker for integration tests. It is the same image as docker-compose.yml, so tests run against
 * the production database engine and version, not an in-memory imitation like H2.
 *
 * <p>{@code @ServiceConnection} makes Spring Boot read the container's JDBC URL, user and password and configure
 * the DataSource from them. No {@code @DynamicPropertySource} boilerplate is needed. Spring starts the container
 * before the DataSource and stops it with the application context.
 */
@TestConfiguration(proxyBeanMethods = false)
class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7-alpine3.24");
    }
}
