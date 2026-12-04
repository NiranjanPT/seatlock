package com.seatlock.booking;

import static com.seatlock.booking.SeatUpdatesIT.assertNothingMore;
import static com.seatlock.booking.SeatUpdatesIT.next;
import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Two booking-service replicas in one JVM, sharing PostgreSQL, Redis and the catalog stub, like two pods behind a
 * load balancer. A client connected to one replica must see seat changes made through the other: the Redis pub/sub
 * fan-out is the only link between their in-memory STOMP brokers.
 *
 * <p>Replica 1 is the usual test application context; replica 2 is started here with {@link SpringApplicationBuilder}
 * on its own random port.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TwoReplicasIT extends AbstractIntegrationTest {

    @Autowired
    PostgreSQLContainer postgres;

    @Autowired
    @Qualifier("redis")
    GenericContainer<?> redisContainer;

    @Autowired
    KafkaContainer kafka;

    @Value("${seatlock.catalog.base-url}")
    String catalogBaseUrl;

    private ConfigurableApplicationContext replica2;
    private int replica2Port;

    /** One per test: with PER_CLASS this instance is shared by all tests, and the client is closed after each. */
    private StompTestClient stomp;
    private final UUID alice = UUID.randomUUID();

    @BeforeAll
    void startReplica2() {
        replica2 = new SpringApplicationBuilder(BookingServiceApplication.class)
                .profiles("test")
                // The test sources' @TestConfiguration classes (Testcontainers, WireMock) are on the classpath and
                // would be component-scanned; replica 2 must use replica 1's infrastructure instead.
                .initializers(context -> context.getBeanFactory()
                        .registerSingleton("excludeTestConfigurations", new ExcludeTestConfigurations()))
                // Command-line arguments: they take precedence over application.yml
                .run("--server.port=0",
                        "--spring.datasource.url=" + postgres.getJdbcUrl(),
                        "--spring.datasource.username=" + postgres.getUsername(),
                        "--spring.datasource.password=" + postgres.getPassword(),
                        "--spring.data.redis.host=" + redisContainer.getHost(),
                        "--spring.data.redis.port=" + redisContainer.getMappedPort(6379),
                        "--seatlock.catalog.base-url=" + catalogBaseUrl,
                        "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers(),
                        "--seatlock.booking.sweeper.enabled=false",
                        "--spring.jmx.enabled=false");
        replica2Port = Integer.parseInt(replica2.getEnvironment().getRequiredProperty("local.server.port"));
    }

    @AfterAll
    void stopReplica2() {
        if (replica2 != null) {
            replica2.close();
        }
    }

    @BeforeEach
    void createClient() {
        stomp = new StompTestClient();
    }

    @AfterEach
    void closeClient() {
        stomp.close();
    }

    private BlockingQueue<Map<String, Object>> subscribeOnReplica2(StompTestClient.Connection connection,
            String destination) {
        SimpleBrokerMessageHandler broker2 = replica2.getBean(SimpleBrokerMessageHandler.class);
        return connection.subscribe(destination, () -> subscriberCount(broker2, destination));
    }

    @Test
    void aHoldMadeOnReplica1ReachesSubscribersOfBothReplicasExactlyOnce() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        try (StompTestClient.Connection onReplica1 = stomp.connect(port, tokenFor(UUID.randomUUID()));
             StompTestClient.Connection onReplica2 = stomp.connect(replica2Port, tokenFor(UUID.randomUUID()))) {
            BlockingQueue<Map<String, Object>> updates1 = subscribe(onReplica1, seatTopic(show.showId()));
            BlockingQueue<Map<String, Object>> updates2 = subscribeOnReplica2(onReplica2, seatTopic(show.showId()));

            HoldResponse hold = hold(alice, show.showId(), "A1");   // through replica 1's REST API

            Map<String, Object> seen1 = next(updates1);
            Map<String, Object> seen2 = next(updates2);
            assertThat(seen2).isEqualTo(seen1)
                    .containsEntry("status", "HELD")
                    .containsEntry("holdId", hold.holdId().toString());
            // One path (Redis) to the local broker: no duplicates on either replica
            assertNothingMore(updates1);
            assertNothingMore(updates2);
        }
    }

    @Test
    void aReleaseOnReplica2ReachesASubscriberOfReplica1() throws InterruptedException {
        ShowSeatingInfo show = catalog.newShow();
        try (StompTestClient.Connection onReplica1 = stomp.connect(port, tokenFor(UUID.randomUUID()))) {
            BlockingQueue<Map<String, Object>> updates = subscribe(onReplica1, seatTopic(show.showId()));
            HoldResponse hold = hold(alice, show.showId(), "B1", "B2");
            assertThat(next(updates)).containsEntry("status", "HELD");

            RestTestClient.bindToServer().baseUrl("http://localhost:" + replica2Port).build()
                    .delete().uri("/api/v1/shows/{showId}/holds/{holdId}", show.showId(), hold.holdId())
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                    .exchange()
                    .expectStatus().isNoContent();

            assertThat(next(updates)).containsEntry("status", "RELEASED")
                    .containsEntry("seatIds", List.of("B1", "B2"));
        }
    }

    /** Leaves {@code @TestConfiguration} classes out of replica 2's component scan. */
    static final class ExcludeTestConfigurations extends TypeExcludeFilter {

        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) {
            return reader.getAnnotationMetadata().isAnnotated(TestConfiguration.class.getName());
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ExcludeTestConfigurations;
        }

        @Override
        public int hashCode() {
            return ExcludeTestConfigurations.class.hashCode();
        }
    }
}
