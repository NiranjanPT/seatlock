package com.seatlock.notification;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.events.BookingTopics;
import com.seatlock.common.web.CorrelationIds;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class for notification ITs: the whole service against Kafka, Redis and Mailpit in containers. Events are
 * published the way booking-service publishes them (JSON text, key = booking id, correlation header); each test uses
 * its own recipient address, so tests never see each other's emails.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @Autowired
    protected KafkaContainer kafka;

    @Autowired
    @Qualifier("mailpit")
    protected GenericContainer<?> mailpitContainer;

    @Autowired
    protected KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    protected MeterRegistry meterRegistry;

    /** The real mail sender, wrapped so a test can make sends fail. Reset after every test. */
    @MockitoSpyBean
    protected JavaMailSender mailSender;

    protected final JsonMapper json = JsonMapper.builder().build();
    protected Mailpit mailpit;

    @BeforeEach
    void setUpMailpit() {
        mailpit = new Mailpit(mailpitContainer.getHost(),
                mailpitContainer.getMappedPort(TestcontainersConfiguration.MAILPIT_HTTP));
    }

    /** A complete, valid event for a fresh recipient. */
    protected static BookingEvent event(BookingEventType type) {
        UUID user = UUID.randomUUID();
        return new BookingEvent(UUID.randomUUID(), type, UUID.randomUUID(), user, "user-" + user + "@example.com",
                "Asha Rao", UUID.randomUUID(), Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS),
                UUID.randomUUID(), "Orbit", "Garden City Cinemas", "Screen 1", "Bengaluru", List.of("A1", "A2"),
                new BigDecimal("300.00"), BookingEvent.CURRENCY_INR,
                type == BookingEventType.FAILED ? null : "7K2M-9QXA-4RTB-H3VZ",
                type == BookingEventType.FAILED ? "PAYMENT_DECLINED" : null, Instant.now());
    }

    /** Publishes as booking-service's outbox relay does. */
    protected void publish(BookingEvent event) {
        publish(BookingTopics.forType(event.type()), event.bookingId().toString(), json.writeValueAsString(event));
    }

    protected void publish(String topic, String key, Object value) {
        publish(topic, key, value, "it-correlation");
    }

    /** Publishes with the given {@code X-Correlation-Id} record header (none if null). */
    protected void publish(String topic, String key, Object value, String correlationId) {
        ProducerRecord<Object, Object> record = new ProducerRecord<>(topic, key, value);
        if (correlationId != null) {
            record.headers().add(CorrelationIds.HEADER, correlationId.getBytes(StandardCharsets.UTF_8));
        }
        kafkaTemplate.send(record).join();
    }

    protected double counter(String name, String tag, String value) {
        return meterRegistry.get(name).tag(tag, value).counter().count();
    }

    // ---------------------------------------------------------------- dead-letter topics

    protected KafkaConsumer<String, byte[]> deadLetterConsumer(String topic) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-test-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(props);
        consumer.subscribe(List.of(BookingTopics.deadLetter(topic)));
        return consumer;
    }

    /** Waits up to {@code timeout} for a dead letter with this key. */
    protected static ConsumerRecord<String, byte[]> awaitDeadLetter(KafkaConsumer<String, byte[]> consumer,
            String key, Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(200))) {
                if (key.equals(record.key())) {
                    return record;
                }
            }
        }
        throw new AssertionError("No dead letter with key " + key + " within " + timeout);
    }

    /** Every dead letter with this key seen within {@code window}. */
    protected static List<ConsumerRecord<String, byte[]>> deadLettersWithin(KafkaConsumer<String, byte[]> consumer,
            String key, Duration window) {
        List<ConsumerRecord<String, byte[]>> found = new ArrayList<>();
        Instant deadline = Instant.now().plus(window);
        while (Instant.now().isBefore(deadline)) {
            consumer.poll(Duration.ofMillis(200)).forEach(record -> {
                if (key.equals(record.key())) {
                    found.add(record);
                }
            });
        }
        return found;
    }

    protected static String header(ConsumerRecord<?, ?> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    protected Map<String, Object> jsonOf(byte[] bytes) {
        return json.readValue(bytes, Map.class);
    }
}
