package com.seatlock.catalog;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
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

    static final String MINIO_USER = "test-minio";
    static final String MINIO_PASSWORD = "test-minio-password";

    /**
     * MinIO built from source (CLAUDE.md decision 8): {@code seatlock/minio:2025-10-15}, never {@code minio/minio}.
     * Build it once with {@code docker compose build minio}.
     */
    @Bean
    GenericContainer<?> minio() {
        return new GenericContainer<>("seatlock/minio:2025-10-15")
                .withEnv("MINIO_ROOT_USER", MINIO_USER)
                .withEnv("MINIO_ROOT_PASSWORD", MINIO_PASSWORD)
                .withExposedPorts(9000)
                .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));
    }

    /** MinIO has no {@code @ServiceConnection}, so its address and keys are passed as plain properties. */
    @Bean
    DynamicPropertyRegistrar minioProperties(@Qualifier("minio") GenericContainer<?> minio) {
        return registry -> {
            registry.add("seatlock.storage.s3.endpoint",
                    () -> "http://" + minio.getHost() + ":" + minio.getMappedPort(9000));
            registry.add("seatlock.storage.s3.access-key", () -> MINIO_USER);
            registry.add("seatlock.storage.s3.secret-key", () -> MINIO_PASSWORD);
        };
    }
}
