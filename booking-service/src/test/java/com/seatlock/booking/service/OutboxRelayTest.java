package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.seatlock.booking.config.OutboxProperties;
import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.booking.repository.OutboxRepository.PendingEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxRelayTest {

    private final OutboxRepository outbox = mock(OutboxRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final TransactionTemplate transaction = mock(TransactionTemplate.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private OutboxRelay relay;

    private final PendingEvent first = event("booking.confirmed");
    private final PendingEvent second = event("booking.cancelled");
    private final PendingEvent third = event("booking.failed");

    private static PendingEvent event(String topic) {
        return new PendingEvent(UUID.randomUUID(), UUID.randomUUID(), topic, "TYPE", "{}", "corr-1");
    }

    @BeforeEach
    void setUp() {
        OutboxProperties properties = new OutboxProperties(new OutboxProperties.Relay(true, Duration.ofMillis(500),
                100), Duration.ofSeconds(1), Duration.ofDays(7), (short) 1);
        relay = new OutboxRelay(outbox, kafka, transaction, properties, new OutboxMetrics(registry, outbox),
                Clock.systemUTC());
        when(transaction.execute(any())).thenAnswer(call ->
                call.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        when(outbox.lockUnsent(100)).thenReturn(List.of(first, second, third));
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<SendResult<String, String>> acked() {
        return CompletableFuture.completedFuture(mock(SendResult.class));
    }

    @Test
    void publishesInOrderAndMarksEachEventSent() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(acked());

        assertThat(relay.publishBatch()).isEqualTo(3);

        verify(outbox).markSent(eq(first.id()), any());
        verify(outbox).markSent(eq(second.id()), any());
        verify(outbox).markSent(eq(third.id()), any());
        assertThat(registry.get("seatlock.outbox.published").tag("topic", "booking.confirmed").counter().count())
                .isEqualTo(1);
    }

    @Test
    void theFirstFailureStopsTheBatchSoLaterEventsKeepTheirOrder() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(acked())
                .thenReturn(CompletableFuture.failedFuture(new KafkaException("broker down")))
                .thenReturn(acked());

        assertThat(relay.publishBatch()).isEqualTo(1);

        verify(outbox).markSent(eq(first.id()), any());
        verify(outbox).markFailed(eq(second.id()), anyString());
        verify(outbox, never()).markSent(eq(second.id()), any());
        verify(outbox, never()).markSent(eq(third.id()), any());
        verify(kafka, times(2)).send(any(ProducerRecord.class));
        assertThat(registry.get("seatlock.outbox.publish.failures").counter().count()).isEqualTo(1);
    }

    @Test
    void aSynchronousSendErrorIsHandledTheSameWay() {
        when(kafka.send(any(ProducerRecord.class))).thenThrow(new KafkaException("metadata timeout"));

        assertThat(relay.publishBatch()).isZero();

        verify(outbox).markFailed(eq(first.id()), anyString());
    }

    @Test
    void recordsAreKeyedByBookingAndCarryIdTypeAndCorrelationHeaders() {
        ProducerRecord<String, String> record = OutboxRelay.record(first);

        assertThat(record.topic()).isEqualTo("booking.confirmed");
        assertThat(record.key()).isEqualTo(first.aggregateId().toString());
        assertThat(new String(record.headers().lastHeader("eventId").value(), StandardCharsets.UTF_8))
                .isEqualTo(first.id().toString());
        assertThat(new String(record.headers().lastHeader("X-Correlation-Id").value(), StandardCharsets.UTF_8))
                .isEqualTo("corr-1");
    }
}
