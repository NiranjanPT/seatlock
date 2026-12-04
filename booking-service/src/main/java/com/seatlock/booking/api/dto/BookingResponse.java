package com.seatlock.booking.api.dto;

import com.seatlock.booking.domain.BookingStatus;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.booking.domain.RefundStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A booking as the API shows it. No personal data beyond what the owner already knows, and no internal payment
 * reference.
 *
 * @param ticketCode    for the QR code; present once CONFIRMED (and kept when CANCELLED)
 * @param failureReason why checkout failed; only when FAILED
 * @param refundStatus  NONE, PENDING (owed, in progress) or REFUNDED
 */
public record BookingResponse(
        UUID bookingId,
        UUID showId,
        UUID holdId,
        BookingStatus status,
        List<String> seatIds,
        BigDecimal amount,
        String currency,
        String ticketCode,
        FailureReason failureReason,
        RefundStatus refundStatus,
        UUID movieId,
        String movieTitle,
        String theatreName,
        String screenName,
        String city,
        Instant showStartTime,
        Instant createdAt,
        Instant confirmedAt,
        Instant cancelledAt) {
}
