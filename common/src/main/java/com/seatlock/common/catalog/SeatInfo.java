package com.seatlock.common.catalog;

/**
 * One seat of a screen's layout.
 *
 * @param seatId    the seat's stable public id: its row label plus number, e.g. {@code "A7"}. booking-service uses it
 *                  in {@code ShowSeat.seatId} and in the Redis lock key {@code seat:{showId}:{seatId}}.
 * @param rowLabel  {@code "A"} for the first (front) row, up to {@code "Z"}
 * @param number    seat number within the row, counted left to right and skipping aisles and gaps
 * @param gridRow   1-based drawing position (row)
 * @param gridCol   1-based drawing position (column), so a client can render aisles and gaps as empty cells
 * @param category  pricing category
 */
public record SeatInfo(String seatId, String rowLabel, int number, int gridRow, int gridCol, SeatCategory category) {
}
