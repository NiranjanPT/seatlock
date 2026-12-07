package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.booking.service.OutboxRelay;
import com.seatlock.common.catalog.ShowSeatingInfo;
import com.seatlock.common.events.BookingTopics;
import com.seatlock.common.web.CorrelationIds;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * The transactional outbox against a real Kafka broker (same image as docker-compose): checkout events reach their
 * topics with key and headers, and relays running in parallel (replicas) publish every event exactly once.
 */
class OutboxRelayIT extends AbstractIntegrationTest {

    @Autowired
    KafkaContainer kafka;

    @Autowired
    OutboxRelay relay;

    @Autowired
    OutboxRepository outbox;

    @Autowired
    TransactionTemplate transaction;

    private final JsonMapper json = JsonMapper.builder().build();
    private final UUID alice = UUID.randomUUID();

    private KafkaConsumer<String, String> consumer(String... topics) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of(topics));
        return consumer;
    }

    /** Polls until {@code done} holds for what was collected (records matching {@code filter}), or 20 seconds. */
    private static List<ConsumerRecord<String, String>> collect(KafkaConsumer<String, String> consumer,
            Predicate<ConsumerRecord<String, String>> filter, Predicate<List<ConsumerRecord<String, String>>> done) {
        List<ConsumerRecord<String, String>> collected = new ArrayList<>();
        Instant deadline = Instant.now().plusSeconds(20);
        while (!done.test(collected) && Instant.now().isBefore(deadline)) {
            consumer.poll(Duration.ofMillis(200)).forEach(record -> {
                if (filter.test(record)) {
                    collected.add(record);
                }
            });
        }
        return collected;
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    @Test
    void theBookingTopicsExistWithThreePartitions() throws Exception {
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                kafka.getBootstrapServers()))) {
            Map<String, TopicDescription> topics = admin.describeTopics(BookingTopics.ALL).allTopicNames().get();
            assertThat(topics).hasSize(3);
            topics.values().forEach(topic -> assertThat(topic.partitions()).hasSize(BookingTopics.PARTITIONS));
        }
    }

    @Test
    void aConfirmedCheckoutIsPublishedKeyedByBookingWithItsHeaders() {
        ShowSeatingInfo show = catalog.newShow();
        UUID holdId = hold(alice, show.showId(), "A1", "B1").holdId();
        BookingResponse booking = client.post().uri("/api/v1/bookings")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(alice)))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header(CorrelationIds.HEADER, "outbox-it-1")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("holdId", holdId))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(BookingResponse.class).returnResult().getResponseBody();
        String key = booking.bookingId().toString();

        try (KafkaConsumer<String, String> consumer = consumer(BookingTopics.CONFIRMED)) {
            List<ConsumerRecord<String, String>> records = collect(consumer, r -> key.equals(r.key()),
                    found -> !found.isEmpty());

            assertThat(records).hasSize(1);
            ConsumerRecord<String, String> record = records.getFirst();
            assertThat(header(record, "eventType")).isEqualTo("CONFIRMED");
            assertThat(header(record, CorrelationIds.HEADER)).isEqualTo("outbox-it-1");
            Map<String, Object> event = json.readValue(record.value(), Map.class);
            assertThat(event).containsEntry("eventId", header(record, "eventId"))
                    .containsEntry("type", "CONFIRMED")
                    .containsEntry("bookingId", key)
                    .containsEntry("userId", alice.toString())
                    .containsEntry("ticketCode", booking.ticketCode())
                    .containsEntry("seatIds", List.of("A1", "B1"))
                    .containsEntry("currency", "INR")
                    .containsEntry("theatreName", CatalogStub.THEATRE_NAME)
                    .containsKeys("amount", "showStartTime", "occurredAt", "email", "name");
        }
        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.sql(
                "SELECT sent_at IS NOT NULL FROM outbox_events WHERE aggregate_id = ?").param(booking.bookingId())
                .query(Boolean.class).single());
    }

    @Test
    void aDeclinedCheckoutIsPublishedToBookingFailed() {
        ShowSeatingInfo show = catalog.newShow();
        UUID holdId = hold(alice, show.showId(), "A2").holdId();
        String body = new String(postCheckout(alice, UUID.randomUUID().toString(), holdId,
                com.seatlock.booking.payment.PaymentSimulation.FAILURE)
                .expectStatus().isEqualTo(402).expectBody().returnResult().getResponseBody(), StandardCharsets.UTF_8);
        String key = (String) json.readValue(body, Map.class).get("bookingId");

        try (KafkaConsumer<String, String> consumer = consumer(BookingTopics.FAILED)) {
            List<ConsumerRecord<String, String>> records = collect(consumer, r -> key.equals(r.key()),
                    found -> !found.isEmpty());

            assertThat(records).hasSize(1);
            assertThat(json.readValue(records.getFirst().value(), Map.class))
                    .containsEntry("type", "FAILED")
                    .containsEntry("failureReason", "PAYMENT_DECLINED")
                    .containsEntry("ticketCode", null);
        }
    }

    /**
     * Three relays at once (two test threads plus the scheduled one) over 30 waiting events: SKIP LOCKED hands every
     * row to exactly one of them, so each event appears on the topic exactly once.
     */
    @Test
    void relaysRunningInParallelPublishEveryEventExactlyOnce() throws Exception {
        Set<String> keys = new HashSet<>();
        transaction.executeWithoutResult(status -> {
            for (int i = 0; i < 30; i++) {
                UUID aggregateId = UUID.randomUUID();
                keys.add(aggregateId.toString());
                outbox.add(UUID.randomUUID(), aggregateId, BookingTopics.CANCELLED, "CANCELLED",
                        "{\"test\":" + i + "}", "parallel-relays", Instant.now());
            }
        });

        CompletableFuture<Integer> relay1 = CompletableFuture.supplyAsync(relay::publishBatch);
        CompletableFuture<Integer> relay2 = CompletableFuture.supplyAsync(relay::publishBatch);
        relay1.get();
        relay2.get();
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql(
                "SELECT count(*) FROM outbox_events WHERE correlation_id = 'parallel-relays' AND sent_at IS NULL")
                .query(Long.class).single() == 0);

        try (KafkaConsumer<String, String> consumer = consumer(BookingTopics.CANCELLED)) {
            // Collect for a while longer than needed, so a duplicate would show up
            Instant settle = Instant.now().plusSeconds(3);
            List<ConsumerRecord<String, String>> records = collect(consumer, r -> keys.contains(r.key()),
                    found -> found.size() >= 30 && Instant.now().isAfter(settle));

            assertThat(records).hasSize(30);
            assertThat(records.stream().map(r -> header(r, "eventId")).distinct()).hasSize(30);
        }
    }

    /**
     * The age gauge reports the OLDEST unpublished event. Read inside the transaction that wrote the events: that
     * connection sees its own uncommitted rows while the scheduled relay (every 100 ms here) cannot, so the test is
     * deterministic; the rollback leaves nothing behind.
     */
    @Test
    void oldestPendingAgeIsTheAgeOfTheOldestUnsentEvent() {
        transaction.executeWithoutResult(status -> {
            outbox.add(UUID.randomUUID(), UUID.randomUUID(), BookingTopics.CANCELLED, "CANCELLED", "{}",
                    "outbox-age", Instant.now().minusSeconds(10));
            outbox.add(UUID.randomUUID(), UUID.randomUUID(), BookingTopics.CANCELLED, "CANCELLED", "{}",
                    "outbox-age", Instant.now().minusSeconds(120));

            assertThat(outbox.oldestUnsentAgeSeconds()).isBetween(119.0, 180.0);
            status.setRollbackOnly();
        });
    }

    @Test
    void oldestPendingAgeIsZeroWhenEverythingIsPublished() {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("UPDATE outbox_events SET sent_at = now() WHERE sent_at IS NULL").update();

            assertThat(outbox.oldestUnsentAgeSeconds()).isZero();
            status.setRollbackOnly();
        });
    }

    @Test
    void outboxMetricsArePublished() {
        client.get().uri("/actuator/prometheus")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class)
                .value(text -> assertThat(text)
                        .contains("seatlock_outbox_pending")
                        .contains("seatlock_outbox_oldest_pending_age_seconds{application=\"booking-service\"}")
                        .contains("seatlock_outbox_published_total{application=\"booking-service\","
                                + "topic=\"booking.confirmed\"}")
                        .contains("seatlock_outbox_publish_failures_total"));
    }
}
