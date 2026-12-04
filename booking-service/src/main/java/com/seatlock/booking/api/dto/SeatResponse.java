package com.seatlock.booking.api.dto;

import com.seatlock.booking.domain.SeatStatus;
import com.seatlock.common.catalog.SeatCategory;
import java.time.Instant;

/**
 * One seat's live state. Who holds a seat is never exposed.
 *
 * @param heldUntil when a HELD seat's hold runs out; null otherwise
 */
public record SeatResponse(String seatId, SeatCategory category, SeatStatus status, Instant heldUntil) {
}
