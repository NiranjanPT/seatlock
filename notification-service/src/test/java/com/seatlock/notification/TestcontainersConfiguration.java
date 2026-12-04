package com.seatlock.notification;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;

/**
 * Real infrastructure for integration tests, same images as docker-compose.yml: Kafka (auto-create off, as in
 * compose), Redis, and Mailpit as the SMTP server, whose HTTP API lets tests read the emails that were sent.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    static final int MAILPIT_SMTP = 1025;
    static final int MAILPIT_HTTP = 8025;

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.4.0")
                .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
                // Consumers join their group at once instead of waiting 3 s for others
                .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0")
                .withEnv("KAFKA_HEAP_OPTS", "-Xmx256m -Xms256m");
    }

    @Bean
    @ServiceConnection(name = "redis")
    GenericContainer<?> redis() {
        return new GenericContainer<>("redis:8.12.0-alpine3.23").withExposedPorts(6379);
    }

    @Bean
    GenericContainer<?> mailpit() {
        return new GenericContainer<>("axllent/mailpit:v1.34.1")
                .withExposedPorts(MAILPIT_SMTP, MAILPIT_HTTP)
                .waitingFor(Wait.forHttp("/livez").forPort(MAILPIT_HTTP));
    }

    /** Points the application's JavaMailSender at Mailpit. */
    @Bean
    DynamicPropertyRegistrar mailpitProperties(GenericContainer<?> mailpit) {
        return registry -> {
            registry.add("spring.mail.host", mailpit::getHost);
            registry.add("spring.mail.port", () -> mailpit.getMappedPort(MAILPIT_SMTP));
        };
    }
}
