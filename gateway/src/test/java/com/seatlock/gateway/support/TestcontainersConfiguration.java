package com.seatlock.gateway.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;

/**
 * Real Redis in Docker (same image as docker-compose.yml) for the rate limiter: the token-bucket Lua script runs in the
 * real engine, not an imitation. {@code @ServiceConnection(name = "redis")} makes Boot point the reactive Redis
 * client at the container.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:8.12.0-alpine3.23").withExposedPorts(6379);
    }
}
