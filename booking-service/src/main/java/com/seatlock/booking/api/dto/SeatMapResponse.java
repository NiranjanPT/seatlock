package com.seatlock.booking.api.dto;

import java.util.List;
import java.util.UUID;

/**
 * Every seat of a show with its state, in layout order. Combine with catalog's {@code GET /api/v1/shows/{id}} (grid
 * positions, prices) to draw the seat map.
 */
public record SeatMapResponse(UUID showId, List<SeatResponse> seats) {
}
