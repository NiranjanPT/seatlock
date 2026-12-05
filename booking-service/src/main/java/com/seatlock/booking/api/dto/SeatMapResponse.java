package com.seatlock.booking.api.dto;

import java.util.List;
import java.util.UUID;

/**
 * Every seat of a show with its state, in layout order. Combine with catalog's {@code GET /api/v1/shows/{id}} (grid
 * positions, prices) to draw the seat map.
 *
 * @param maxSeatsPerHold the most seats one hold may contain ({@code MAX_SEATS_PER_HOLD}), so the seat page can stop
 *                        the selection there instead of hard-coding the limit
 */
public record SeatMapResponse(UUID showId, int maxSeatsPerHold, List<SeatResponse> seats) {
}
