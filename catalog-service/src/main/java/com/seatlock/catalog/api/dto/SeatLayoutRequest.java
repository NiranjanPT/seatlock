package com.seatlock.catalog.api.dto;

import com.seatlock.catalog.domain.SeatLayoutBuilder;
import com.seatlock.common.catalog.SeatCategory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;

/**
 * Seat-layout builder input. Example: 10 rows × 14 cols, rows A–D SILVER, E–H GOLD, I–J RECLINER, an aisle at
 * column 7, and a gap at row 10 col 1.
 *
 * @param rowCategories one category per row, front (A) first
 * @param aisleColumns  1-based columns left empty in every row
 * @param gaps          single empty cells
 */
public record SeatLayoutRequest(
        @NotNull @Min(1) @Max(SeatLayoutBuilder.MAX_ROWS) Integer rows,
        @NotNull @Min(1) @Max(SeatLayoutBuilder.MAX_COLS) Integer cols,
        @NotNull @Size(min = 1, max = SeatLayoutBuilder.MAX_ROWS) List<@NotNull SeatCategory> rowCategories,
        Set<@NotNull Integer> aisleColumns,
        @Size(max = 500) List<@Valid @NotNull Cell> gaps) {

    /** A grid cell, 1-based. */
    public record Cell(@NotNull Integer row, @NotNull Integer col) {
    }
}
