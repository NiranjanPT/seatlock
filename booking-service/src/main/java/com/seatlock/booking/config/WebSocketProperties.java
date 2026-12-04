package com.seatlock.booking.config;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.websocket.*}: the STOMP endpoint {@code /ws} for live seat updates.
 *
 * @param allowedOrigins browser origins allowed to open the WebSocket ({@code WS_ALLOWED_ORIGINS}, comma-separated).
 *                       Checked on the HTTP upgrade request; any other {@code Origin} gets 403. This is what stops a
 *                       malicious site from opening a socket from a victim's browser (cross-site WebSocket hijacking).
 * @param heartbeat      how often the server sends, and expects to receive, a STOMP heart-beat. Lets both sides notice
 *                       a dead connection (e.g. a laptop that went to sleep) and keeps proxies from closing idle ones.
 */
@Validated
@ConfigurationProperties("seatlock.websocket")
public record WebSocketProperties(
        @NotEmpty List<String> allowedOrigins,
        @NotNull @DurationMin(seconds = 1) Duration heartbeat) {
}
