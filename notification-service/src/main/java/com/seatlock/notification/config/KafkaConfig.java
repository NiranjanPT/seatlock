package com.seatlock.notification.config;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingTopics;
import com.seatlock.notification.service.EventInProgressException;
import com.seatlock.notification.service.InvalidEventException;
import com.seatlock.notification.service.NotificationMetrics;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaConsumerFactoryCustomizer;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

/**
 * How notification-service consumes booking events and what happens when one cannot be handled.
 *
 * <pre>
 *  record ─► ErrorHandlingDeserializer(JSON → BookingEvent)
 *              │ bad bytes ─────────────────────────────────────────────► &lt;topic&gt;.DLT at once (never retried)
 *              ▼
 *            listener ─► validate ─ invalid ─────────────────────────────► &lt;topic&gt;.DLT at once (never retried)
 *              │ send fails (SMTP/Redis) ─► retry, exponential backoff, 3 attempts ─► &lt;topic&gt;.DLT
 *              │ claimed by another consumer ─► retry every 20s ×4 (until a crashed claim expires) ─► DLT
 *              ▼
 *            email sent, offset committed
 * </pre>
 *
 * A poison message therefore never blocks its partition: after its retries it is parked on the dead-letter topic
 * (with the original bytes and the exception in headers) and consumption goes on. DLT records can be inspected in
 * Kafka UI and replayed once the cause is fixed.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    /**
     * Topics: the three booking topics (also declared by booking-service; creation is idempotent, so either service
     * may start first) and their dead-letter topics, which belong to this consumer. Same partition count, because a
     * failed record goes to the same partition number of the DLT.
     */
    @Bean
    KafkaAdmin.NewTopics notificationTopics(NotificationProperties properties) {
        List<NewTopic> topics = new ArrayList<>();
        for (String topic : BookingTopics.ALL) {
            topics.add(topic(topic, properties.topicReplicas()));
            topics.add(topic(BookingTopics.deadLetter(topic), properties.topicReplicas()));
        }
        return new KafkaAdmin.NewTopics(topics.toArray(NewTopic[]::new));
    }

    private static NewTopic topic(String name, short replicas) {
        return TopicBuilder.name(name).partitions(BookingTopics.PARTITIONS).replicas(replicas).build();
    }

    /**
     * Deserialisers wrapped in {@link ErrorHandlingDeserializer}: a record that is not valid JSON for a
     * {@link BookingEvent} does not throw inside the Kafka client (which would retry it forever); it reaches the
     * error handler as a {@code DeserializationException}, which is not retryable, so it goes to the DLT.
     * Type headers are ignored: every booking topic carries {@link BookingEvent}.
     */
    @Bean
    DefaultKafkaConsumerFactoryCustomizer bookingEventDeserializers() {
        return factory -> {
            @SuppressWarnings("unchecked")
            DefaultKafkaConsumerFactory<String, BookingEvent> consumers =
                    (DefaultKafkaConsumerFactory<String, BookingEvent>) factory;
            consumers.setKeyDeserializer(new ErrorHandlingDeserializer<>(new StringDeserializer()));
            consumers.setValueDeserializer(new ErrorHandlingDeserializer<>(
                    new JacksonJsonDeserializer<>(BookingEvent.class, false)));
        };
    }

    /**
     * The producer is only used to write dead letters. Their value is either the original bytes (the record could not
     * be deserialised) or a {@link BookingEvent} (it could, but handling failed), so serialisation depends on the type.
     */
    @Bean
    DefaultKafkaProducerFactoryCustomizer deadLetterSerializers() {
        return factory -> {
            JacksonJsonSerializer<Object> json = new JacksonJsonSerializer<>();
            json.setAddTypeInfo(false);
            @SuppressWarnings("unchecked")
            DefaultKafkaProducerFactory<Object, Object> producers = (DefaultKafkaProducerFactory<Object, Object>) factory;
            producers.setKeySerializer(byType(new StringSerializer(), new StringSerializer()));
            producers.setValueSerializer(byType(new StringSerializer(), json));
        };
    }

    private static DelegatingByTypeSerializer byType(Serializer<?> strings, Serializer<?> objects) {
        return new DelegatingByTypeSerializer(Map.of(
                byte[].class, new ByteArraySerializer(),
                String.class, strings,
                Object.class, objects), true);
    }

    /** Failed records go to {@code <topic>.DLT}, same partition; each one is counted and logged (ids only). */
    @Bean
    DeadLetterPublishingRecoverer deadLetterPublishingRecoverer(KafkaOperations<Object, Object> kafka) {
        return new DeadLetterPublishingRecoverer(kafka,
                (record, exception) -> new TopicPartition(BookingTopics.deadLetter(record.topic()),
                        record.partition()));
    }

    /**
     * Picked up by Boot for the listener container. Retries are <b>blocking</b> (the partition waits): simple, keeps
     * order, and fine at this volume; non-blocking retry topics would be the next step at scale.
     */
    @Bean
    CommonErrorHandler kafkaErrorHandler(DeadLetterPublishingRecoverer deadLetters, NotificationProperties properties,
            NotificationMetrics metrics) {
        ConsumerRecordRecoverer countingRecoverer = (record, exception) -> {
            deadLetters.accept(record, exception);
            metrics.deadLettered(record.topic());
            log.warn("Record of booking {} from {} moved to {}: {}", record.key(), record.topic(),
                    BookingTopics.deadLetter(record.topic()), rootCauseName(exception));
        };

        NotificationProperties.Retry retry = properties.retry();
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(retry.attempts() - 1);
        backOff.setInitialInterval(retry.initialInterval().toMillis());
        backOff.setMultiplier(retry.multiplier());
        backOff.setMaxInterval(retry.maxInterval().toMillis());

        DefaultErrorHandler handler = new DefaultErrorHandler(countingRecoverer, backOff);
        // Retrying cannot fix a malformed event (DeserializationException is not retryable by default either)
        handler.addNotRetryableExceptions(InvalidEventException.class);
        FixedBackOff inProgress = new FixedBackOff(properties.inProgress().interval().toMillis(),
                properties.inProgress().retries());
        handler.setBackOffFunction((record, exception) -> backOffFor(exception, inProgress));
        return handler;
    }

    /** Its own backoff for "claimed by someone else"; null = the default exponential one. */
    static BackOff backOffFor(Exception exception, BackOff inProgress) {
        for (Throwable t = exception; t != null; t = t.getCause()) {
            if (t instanceof EventInProgressException) {
                return inProgress;
            }
        }
        return null;
    }

    /** Only the class name: exception messages from SMTP servers can contain the recipient's address. */
    static String rootCauseName(Throwable exception) {
        Throwable root = exception;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName();
    }
}
