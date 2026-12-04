package com.seatlock.catalog.api.dto;

import com.seatlock.common.catalog.SeatInfo;
import java.util.List;

/** A screen's seat map; {@code seats} are ordered by grid row, then column. */
public record SeatLayoutResponse(int rows, int cols, int seatCount, List<SeatInfo> seats) {
}
