package com.seatlock.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.common.events.BookingEventType;
import com.seatlock.common.events.BookingTopics;
import com.seatlock.notification.Mailpit.Email;
import jakarta.mail.internet.MimeMessage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.mail.MailSendException;

/**
 * Booking events in, emails out, end to end: Kafka → listener → Redis deduplication → Thymeleaf → SMTP (Mailpit).
 * Also what happens when things go wrong: duplicates, poison messages, invalid events, a flaky or dead SMTP server,
 * and a consumer that crashed while sending. And that the recipient's address never reaches the logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class NotificationIT extends AbstractIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    private List<Email> awaitEmails(String address, int count) {
        return await().atMost(WAIT).pollInterval(Duration.ofMillis(200))
                .until(() -> mailpit.emailsTo(address), emails -> emails.size() >= count);
    }

    /** Makes the SMTP send fail for {@code address}: the first {@code failures} times, or always if negative. */
    private AtomicInteger failSendsTo(String address, int failures) {
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(call -> {
            MimeMessage message = call.getArgument(0);
            if (message.getAllRecipients()[0].toString().equals(address)) {
                int attempt = attempts.incrementAndGet();
                if (failures < 0 || attempt <= failures) {
                    throw new MailSendException("Simulated SMTP failure for <" + address + ">");
                }
            }
            return call.callRealMethod();
        }).when(mailSender).send(any(MimeMessage.class));
        return attempts;
    }

    @Test
    void allListenersConsumeInTheConfiguredGroup() {
        assertThat(listeners.getListenerContainers())
                .hasSize(3)
                .allSatisfy(container -> assertThat(container.getGroupId()).isEqualTo("notification-service"));
    }

    @Test
    void aConfirmedBookingSendsTheTicketEmail(CapturedOutput output) {
        BookingEvent event = event(BookingEventType.CONFIRMED);
        double sentBefore = counter("seatlock.emails.sent", "type", "confirmed");

        publish(event);

        Email email = awaitEmails(event.email(), 1).getFirst();
        assertThat(email.subject()).startsWith("Your tickets for Orbit – ");
        assertThat(email.html()).contains("Asha Rao", "7K2M-9QXA-4RTB-H3VZ", "Garden City Cinemas", "Screen 1",
                "A1, A2", "₹300.00", event.bookingId().toString());
        await().atMost(WAIT).until(() -> counter("seatlock.emails.sent", "type", "confirmed") == sentBefore + 1);
        assertThat(output.getAll()).contains(event.bookingId().toString()).doesNotContain(event.email());
    }

    @Test
    void theRecordsCorrelationIdIsLoggedAndAMalformedOneIsReplaced(CapturedOutput output) {
        BookingEvent tagged = event(BookingEventType.CONFIRMED);
        BookingEvent malformed = event(BookingEventType.CONFIRMED);
        String topic = BookingTopics.forType(BookingEventType.CONFIRMED);

        publish(topic, tagged.bookingId().toString(), json.writeValueAsString(tagged), "smoke-it-42");
        publish(topic, malformed.bookingId().toString(), json.writeValueAsString(malformed), "evil\nINFO fake line");
        awaitEmails(tagged.email(), 1);
        awaitEmails(malformed.email(), 1);

        // The plain log pattern prints [service,correlationId] (seatlock-logging-plain.yml in common)
        await().atMost(WAIT).untilAsserted(() -> assertThat(output.getAll())
                .containsPattern("\\[notification-service,smoke-it-42\\].*Sent CONFIRMED email for booking "
                        + tagged.bookingId())
                .containsPattern("\\[notification-service,[0-9a-f-]{36}\\].*Sent CONFIRMED email for booking "
                        + malformed.bookingId())
                .doesNotContain("evil"));
    }

    @Test
    void theSameEventDeliveredTwiceSendsOneEmail() {
        BookingEvent event = event(BookingEventType.CONFIRMED);
        double duplicatesBefore = meterRegistry.get("seatlock.notifications.duplicates").counter().count();

        publish(event);
        awaitEmails(event.email(), 1);
        publish(event);

        await().atMost(WAIT).until(() ->
                meterRegistry.get("seatlock.notifications.duplicates").counter().count() == duplicatesBefore + 1);
        assertThat(mailpit.emailsTo(event.email())).hasSize(1);
    }

    @Test
    void cancelledAndFailedBookingsGetTheirOwnEmails() {
        BookingEvent cancelled = event(BookingEventType.CANCELLED);
        BookingEvent failed = event(BookingEventType.FAILED);

        publish(cancelled);
        publish(failed);

        Email cancelledEmail = awaitEmails(cancelled.email(), 1).getFirst();
        assertThat(cancelledEmail.subject()).isEqualTo("Booking cancelled: Orbit");
        assertThat(cancelledEmail.html()).contains("has been cancelled", "will be refunded", "₹300.00");
        Email failedEmail = awaitEmails(failed.email(), 1).getFirst();
        assertThat(failedEmail.subject()).isEqualTo("Your booking for Orbit did not go through");
        assertThat(failedEmail.html()).contains("Your payment was declined", "have been released");
    }

    @Test
    void aPoisonMessageGoesStraightToTheDeadLetterTopic() {
        String key = UUID.randomUUID().toString();
        double failedBefore = counter("seatlock.emails.failed", "type", "confirmed");
        double deadBefore = counter("seatlock.notifications.dead.lettered", "topic", BookingTopics.CONFIRMED);

        try (KafkaConsumer<String, byte[]> dlt = deadLetterConsumer(BookingTopics.CONFIRMED)) {
            publish(BookingTopics.CONFIRMED, key, "this is not json".getBytes(StandardCharsets.UTF_8));

            ConsumerRecord<String, byte[]> dead = awaitDeadLetter(dlt, key, WAIT);

            // The original bytes are kept, with the reason and origin in headers, for inspection and replay
            assertThat(new String(dead.value(), StandardCharsets.UTF_8)).isEqualTo("this is not json");
            assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_FQCN)).contains("DeserializationException");
            assertThat(header(dead, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(BookingTopics.CONFIRMED);
            assertThat(header(dead, KafkaHeaders.DLT_ORIGINAL_CONSUMER_GROUP)).isEqualTo("notification-service");
            // Same partition number as the original record (the header is a 4-byte int)
            assertThat(dead.partition()).isEqualTo(ByteBuffer.wrap(
                    dead.headers().lastHeader(KafkaHeaders.DLT_ORIGINAL_PARTITION).value()).getInt());
        }
        await().atMost(WAIT).until(() ->
                counter("seatlock.notifications.dead.lettered", "topic", BookingTopics.CONFIRMED) == deadBefore + 1);
        // Never retried: no send was attempted
        assertThat(counter("seatlock.emails.failed", "type", "confirmed")).isEqualTo(failedBefore);
    }

    @Test
    void anInvalidEventIsDeadLetteredWithoutRetriesOrLeakingTheAddress(CapturedOutput output) {
        // A CONFIRMED event without a ticket code, published to the wrong topic
        BookingEvent valid = event(BookingEventType.CONFIRMED);
        BookingEvent invalid = new BookingEvent(valid.eventId(), valid.type(), valid.bookingId(), valid.userId(),
                valid.email(), valid.name(), valid.showId(), valid.showStartTime(), valid.movieId(),
                valid.movieTitle(), valid.theatreName(), valid.screenName(), valid.city(), valid.seatIds(),
                valid.amount(), valid.currency(), null, null, valid.occurredAt());
        AtomicInteger sends = failSendsTo(valid.email(), 0);

        try (KafkaConsumer<String, byte[]> dlt = deadLetterConsumer(BookingTopics.FAILED)) {
            publish(BookingTopics.FAILED, invalid.bookingId().toString(), json.writeValueAsString(invalid));

            ConsumerRecord<String, byte[]> dead = awaitDeadLetter(dlt, invalid.bookingId().toString(), WAIT);

            assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN)).contains("InvalidEventException");
            assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("ticketCode", "does not match topic")
                    .doesNotContain(valid.email());
            assertThat(jsonOf(dead.value())).containsEntry("eventId", invalid.eventId().toString());
        }
        assertThat(sends).hasValue(0);
        assertThat(mailpit.emailsTo(valid.email())).isEmpty();
        assertThat(output.getAll()).doesNotContain(valid.email());
    }

    @Test
    void aTransientSmtpFailureIsRetriedAndTheEmailSentOnce() {
        BookingEvent event = event(BookingEventType.CONFIRMED);
        AtomicInteger attempts = failSendsTo(event.email(), 1);
        double failedBefore = counter("seatlock.emails.failed", "type", "confirmed");

        publish(event);

        awaitEmails(event.email(), 1);
        assertThat(attempts).hasValue(2);
        assertThat(counter("seatlock.emails.failed", "type", "confirmed")).isEqualTo(failedBefore + 1);
        assertThat(mailpit.emailsTo(event.email())).hasSize(1);
    }

    @Test
    void anSmtpServerThatKeepsFailingSendsTheEventToTheDltAfterThreeAttempts(CapturedOutput output) {
        BookingEvent event = event(BookingEventType.CONFIRMED);
        AtomicInteger attempts = failSendsTo(event.email(), -1);
        double failedBefore = counter("seatlock.emails.failed", "type", "confirmed");
        String key = event.bookingId().toString();

        try (KafkaConsumer<String, byte[]> dlt = deadLetterConsumer(BookingTopics.CONFIRMED)) {
            publish(event);

            ConsumerRecord<String, byte[]> dead = awaitDeadLetter(dlt, key, WAIT);

            assertThat(header(dead, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN)).contains("EmailDeliveryException");
            assertThat(jsonOf(dead.value())).containsEntry("eventId", event.eventId().toString());
        }
        assertThat(attempts).hasValue(3);
        assertThat(counter("seatlock.emails.failed", "type", "confirmed")).isEqualTo(failedBefore + 3);
        // The claim was given back, so the event can be replayed from the DLT later
        assertThat(redis.hasKey("notification:event:" + event.eventId())).isFalse();
        assertThat(output.getAll()).doesNotContain(event.email());
    }

    /**
     * A consumer claimed the event and crashed while sending (its PROCESSING claim is left behind). The redelivered
     * event waits for the claim to expire instead of going to the DLT, then sends the email.
     */
    @Test
    void anEventClaimedByACrashedConsumerIsStillSentOnceTheClaimExpires() {
        BookingEvent event = event(BookingEventType.CONFIRMED);
        redis.opsForValue().set("notification:event:" + event.eventId(), "PROCESSING", Duration.ofSeconds(1));

        try (KafkaConsumer<String, byte[]> dlt = deadLetterConsumer(BookingTopics.CONFIRMED)) {
            publish(event);

            assertThat(awaitEmails(event.email(), 1)).hasSize(1);
            assertThat(deadLettersWithin(dlt, event.bookingId().toString(), Duration.ofSeconds(2))).isEmpty();
        }
        assertThat(redis.opsForValue().get("notification:event:" + event.eventId())).isEqualTo("SENT");
    }
}
