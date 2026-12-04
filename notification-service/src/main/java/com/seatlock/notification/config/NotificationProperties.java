package com.seatlock.notification.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.time.ZoneId;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.notification.*}.
 *
 * @param mail          sender address and how times are shown in emails
 * @param retry         ordinary failures (SMTP down, Redis hiccup): exponential backoff, then the dead-letter topic
 * @param inProgress    an event another consumer has claimed but not finished (or crashed while sending): retried
 *                      long enough for that claim to expire, so the email is sent rather than dead-lettered
 * @param dedup         Redis keys of handled events
 * @param topicReplicas replication factor of the topics this service declares (1 locally)
 */
@Validated
@ConfigurationProperties("seatlock.notification")
public record NotificationProperties(
        @NotNull @Valid Mail mail,
        @NotNull @Valid Retry retry,
        @NotNull @Valid InProgress inProgress,
        @NotNull @Valid Dedup dedup,
        @Min(1) short topicReplicas) {

    /**
     * @param from        the From header, e.g. {@code SeatLock <no-reply@seatlock.local>}
     * @param displayZone time zone show times are written in (the theatres' zone)
     */
    public record Mail(@NotBlank String from, @NotNull ZoneId displayZone) {
    }

    /**
     * @param attempts        deliveries in total, the first one included (3 = 1 try + 2 retries)
     * @param initialInterval wait before the first retry
     * @param multiplier      each further wait is this much longer
     * @param maxInterval     longest single wait
     */
    public record Retry(@Min(1) int attempts, @NotNull Duration initialInterval,
            @DecimalMin("1.0") double multiplier, @NotNull Duration maxInterval) {
    }

    /**
     * @param interval wait between attempts
     * @param retries  attempts after the first; {@code interval × retries} must exceed {@code dedup.processingTtl}
     */
    public record InProgress(@NotNull Duration interval, @Min(1) int retries) {
    }

    /**
     * @param processingTtl how long a claim ("I am sending this") lives; a crashed consumer's claim expires after this
     * @param sentTtl       how long a handled event id is remembered (longer than any realistic redelivery)
     */
    public record Dedup(@NotNull Duration processingTtl, @NotNull Duration sentTtl) {
    }
}
