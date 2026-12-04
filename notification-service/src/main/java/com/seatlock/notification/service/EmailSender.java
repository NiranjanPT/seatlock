package com.seatlock.notification.service;

import com.seatlock.common.events.BookingEvent;
import com.seatlock.notification.config.NotificationProperties;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.thymeleaf.ITemplateEngine;
import org.thymeleaf.context.Context;

/**
 * Renders a booking event into an HTML email (Thymeleaf templates under {@code templates/email/}) and sends it over
 * SMTP: Mailpit locally ({@code localhost:1025}, inbox at {@code localhost:8025}), any SMTP relay elsewhere.
 */
@Component
public class EmailSender {

    private static final Locale INDIA = Locale.forLanguageTag("en-IN");
    private static final DateTimeFormatter SHOW_TIME = DateTimeFormatter.ofPattern("EEE d MMM yyyy, h:mm a", INDIA);

    private final JavaMailSender mailSender;
    private final ITemplateEngine templates;
    private final NotificationProperties.Mail properties;

    public EmailSender(JavaMailSender mailSender, ITemplateEngine templates, NotificationProperties properties) {
        this.mailSender = mailSender;
        this.templates = templates;
        this.properties = properties.mail();
    }

    /** @throws EmailDeliveryException rendering or sending failed (retried by the error handler) */
    public void send(BookingEvent event) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(properties.from());
            helper.setTo(event.email());
            helper.setSubject(subject(event));
            helper.setText(render(event), true);
            mailSender.send(message);
        } catch (MessagingException | MailException e) {
            throw new EmailDeliveryException(event.bookingId(), e);
        }
    }

    String subject(BookingEvent event) {
        return switch (event.type()) {
            case CONFIRMED -> "Your tickets for " + event.movieTitle() + " – " + showTime(event);
            case CANCELLED -> "Booking cancelled: " + event.movieTitle();
            case FAILED -> "Your booking for " + event.movieTitle() + " did not go through";
        };
    }

    String render(BookingEvent event) {
        Context context = new Context(INDIA);
        context.setVariable("event", event);
        context.setVariable("showTime", showTime(event));
        context.setVariable("seats", String.join(", ", event.seatIds()));
        context.setVariable("amount", money(event.amount()));
        context.setVariable("reason", reason(event.failureReason()));
        return templates.process(template(event), context);
    }

    private static String template(BookingEvent event) {
        return switch (event.type()) {
            case CONFIRMED -> "email/booking-confirmed";
            case CANCELLED -> "email/booking-cancelled";
            case FAILED -> "email/booking-failed";
        };
    }

    private String showTime(BookingEvent event) {
        return SHOW_TIME.format(event.showStartTime().atZone(properties.displayZone()));
    }

    private static String money(BigDecimal amount) {
        return NumberFormat.getCurrencyInstance(INDIA).format(amount);
    }

    /** A sentence for the user, from booking-service's failure reason. */
    static String reason(String failureReason) {
        if (failureReason == null) {
            return null;
        }
        return switch (failureReason) {
            case "PAYMENT_DECLINED" -> "Your payment was declined. You have not been charged.";
            case "HOLD_LOST" -> "Your seat reservation ran out before the payment completed.";
            case "ABANDONED" -> "Checkout did not complete in time.";
            default -> "The payment could not be completed.";
        };
    }
}
