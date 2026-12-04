package com.seatlock.catalog.domain;

import com.seatlock.common.catalog.SeatCategory;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Turns the admin's seat-layout description into seats. Pure logic with no Spring or JPA, so it is unit-tested
 * directly ({@code SeatLayoutBuilderTest}).
 *
 * <p>Rules:
 * <ul>
 *   <li>Rows are labelled {@code A} (front, nearest the screen) to {@code Z}, so at most 26 rows.</li>
 *   <li>Every row has one category ({@code rowCategories[i]} for row {@code i + 1}).</li>
 *   <li>{@code aisleColumns} are empty in every row; {@code gaps} are single empty cells (pillars, wheelchair
 *       spaces).</li>
 *   <li>Seat numbers count the real seats in a row left to right, so {@code A1..A10} stay contiguous across an
 *       aisle.</li>
 * </ul>
 */
public final class SeatLayoutBuilder {

    public static final int MAX_ROWS = 26;
    public static final int MAX_COLS = 50;

    /** A single grid cell, 1-based. */
    public record Cell(int row, int col) {
    }

    private SeatLayoutBuilder() {
    }

    /**
     * @throws InvalidLayoutException if the description is inconsistent (sizes, out-of-range cells, no seats at all)
     */
    public static List<Seat> build(int rows, int cols, List<SeatCategory> rowCategories, Set<Integer> aisleColumns,
            Set<Cell> gaps) {
        if (rows < 1 || rows > MAX_ROWS) {
            throw new InvalidLayoutException("rows must be between 1 and " + MAX_ROWS);
        }
        if (cols < 1 || cols > MAX_COLS) {
            throw new InvalidLayoutException("cols must be between 1 and " + MAX_COLS);
        }
        if (rowCategories.size() != rows) {
            throw new InvalidLayoutException(
                    "rowCategories must have exactly one entry per row (" + rows + "), got " + rowCategories.size());
        }
        for (int aisle : aisleColumns) {
            if (aisle < 1 || aisle > cols) {
                throw new InvalidLayoutException("aisle column " + aisle + " is outside 1.." + cols);
            }
        }
        for (Cell gap : gaps) {
            if (gap.row() < 1 || gap.row() > rows || gap.col() < 1 || gap.col() > cols) {
                throw new InvalidLayoutException(
                        "gap (" + gap.row() + "," + gap.col() + ") is outside the " + rows + "x" + cols + " grid");
            }
        }

        List<Seat> seats = new ArrayList<>();
        for (int row = 1; row <= rows; row++) {
            String label = String.valueOf((char) ('A' + row - 1));
            SeatCategory category = rowCategories.get(row - 1);
            int number = 0;
            for (int col = 1; col <= cols; col++) {
                if (aisleColumns.contains(col) || gaps.contains(new Cell(row, col))) {
                    continue;
                }
                seats.add(new Seat(label, ++number, row, col, category));
            }
        }
        if (seats.isEmpty()) {
            throw new InvalidLayoutException("the layout has no seats");
        }
        return seats;
    }

    /** The layout description is invalid; the API answers 400. */
    public static class InvalidLayoutException extends RuntimeException {
        public InvalidLayoutException(String message) {
            super(message);
        }
    }
}
