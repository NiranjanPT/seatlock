package com.seatlock.booking;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real infrastructure in Docker for integration tests, using the same images as docker-compose.yml, so tests run
 * against the production engines and versions rather than in-memory imitations.
 *
 * <p>{@code @ServiceConnection} makes Spring Boot configure the DataSource and Redis from the containers. Spring starts
 * them before the beans that need them and stops them with the application context.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18.7-alpine3.24");
    }

    /**
     * Same image as docker-compose (apache/kafka, KRaft). Auto-create is off as in compose, so the topics must come
     * from the application's NewTopic beans; a small heap keeps the container light.
     */
    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.4.0")
                .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
                .withEnv("KAFKA_HEAP_OPTS", "-Xmx256m -Xms256m");
    }

    /** Redis has no dedicated Testcontainers module; {@code name = "redis"} tells Boot what the container is. */
    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:8.12.0-alpine3.23").withExposedPorts(6379);
    }
}
