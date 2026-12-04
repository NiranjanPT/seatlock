package com.seatlock.booking.service;

import com.seatlock.booking.config.OutboxProperties;
import com.seatlock.booking.repository.OutboxRepository;
import com.seatlock.booking.repository.OutboxRepository.PendingEvent;
import com.seatlock.common.web.CorrelationIds;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox events to Kafka: the second half of the transactional outbox.
 *
 * <p>One run = one database transaction:
 * <ol>
 *   <li>lock the oldest unsent events with {@code SELECT ... FOR UPDATE SKIP LOCKED} (other replicas' relays skip
 *       them and take the next ones, so nobody publishes the same row concurrently);</li>
 *   <li>send each one and <b>wait for Kafka's acknowledgement</b> ({@code acks=all}, idempotent producer);</li>
 *   <li>mark it sent; commit.</li>
 * </ol>
 * The first failure stops the batch (the rest stay unsent, in order, for the next run): one booking's events are
 * never published out of order by this relay.
 *
 * <p>Delivery is <b>at-least-once</b>: if the relay dies after Kafka acknowledged but before the commit, the next run
 * sends the event again. Consumers therefore deduplicate by {@code eventId}. "Exactly once" end to end would need
 * Kafka transactions spanning the database, which do not exist; at-least-once + idempotent consumers is the standard
 * answer.
 *
 * <p>While waiting for Kafka, only the locked outbox rows are held; bookings, holds and seats are never locked here.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    static final String EVENT_ID_HEADER = "eventId";
    static final String EVENT_TYPE_HEADER = "eventType";

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate transaction;
    private final OutboxProperties properties;
    private final OutboxMetrics metrics;
    private final Clock clock;

    public OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka, TransactionTemplate transaction,
            OutboxProperties properties, OutboxMetrics metrics, Clock clock) {
        this.outbox = outbox;
        this.kafka = kafka;
        this.transaction = transaction;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    /** @return how many events this run published */
    public int publishBatch() {
        Integer published = transaction.execute(status -> {
            List<PendingEvent> batch = outbox.lockUnsent(properties.relay().batchSize());
            int count = 0;
            for (PendingEvent event : batch) {
                if (!publish(event)) {
                    break;
                }
                outbox.markSent(event.id(), clock.instant());
                metrics.published(event.topic());
                count++;
            }
            return count;
        });
        return published == null ? 0 : published;
    }

    /** Sends one event and waits for the broker's acknowledgement. Records the failure on the row if it fails. */
    private boolean publish(PendingEvent event) {
        MDC.put(CorrelationIds.MDC_KEY, event.correlationId());
        try {
            kafka.send(record(event)).get(properties.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
            log.debug("Published outbox event {} to {}", event.id(), event.topic());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(event, e);
            return false;
        } catch (Exception e) {
            fail(event, e);
            return false;
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }

    private void fail(PendingEvent event, Exception e) {
        // The exception text comes from the client/broker; the payload (with personal data) is never logged
        String error = e.getClass().getSimpleName() + ": " + e.getMessage();
        outbox.markFailed(event.id(), error);
        metrics.publishFailed();
        log.warn("Outbox event {} ({}) not published, will retry: {}", event.id(), event.topic(), error);
    }

    /** Key = booking id (one booking's events share a partition); id, type and correlation id as headers. */
    static ProducerRecord<String, String> record(PendingEvent event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(event.topic(), event.aggregateId().toString(),
                event.payload());
        record.headers().add(EVENT_ID_HEADER, event.id().toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add(EVENT_TYPE_HEADER, event.eventType().getBytes(StandardCharsets.UTF_8));
        if (event.correlationId() != null) {
            record.headers().add(CorrelationIds.HEADER, event.correlationId().getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }
}
