package com.seatlock.notification.service;

import com.seatlock.common.events.BookingEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Turns one booking event into one email, exactly once in the normal case (see {@link EventDeduplicator} for the
 * crash case). Logs ids only: the event's email and name are personal data.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final EventDeduplicator deduplicator;
    private final EmailSender emailSender;
    private final NotificationMetrics metrics;

    public NotificationService(EventDeduplicator deduplicator, EmailSender emailSender, NotificationMetrics metrics) {
        this.deduplicator = deduplicator;
        this.emailSender = emailSender;
        this.metrics = metrics;
    }

    /**
     * @throws EventInProgressException another consumer holds the claim (retried later)
     * @throws EmailDeliveryException   sending failed (claim given back; retried, then dead-lettered)
     */
    public void handle(BookingEvent event) {
        switch (deduplicator.claim(event.eventId())) {
            case ALREADY_SENT -> {
                metrics.duplicate();
                log.info("Event {} (booking {}) was already handled; skipping", event.eventId(), event.bookingId());
                return;
            }
            case IN_PROGRESS -> throw new EventInProgressException(event.eventId());
            case CLAIMED -> {
                // handled below
            }
        }
        try {
            emailSender.send(event);
        } catch (RuntimeException e) {
            deduplicator.releaseClaim(event.eventId());
            metrics.failed(event.type());
            throw e;
        }
        deduplicator.markSent(event.eventId());
        metrics.sent(event.type());
        log.info("Sent {} email for booking {} (event {})", event.type(), event.bookingId(), event.eventId());
    }
}
