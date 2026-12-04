package com.seatlock.catalog.domain;

import com.seatlock.common.catalog.SeatCategory;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/**
 * One seat in a layout. An {@code @Embeddable} value, not an entity: a seat only exists as part of its layout, so it
 * has no id of its own and is saved and deleted together with the layout.
 */
@Embeddable
public class Seat {

    @Column(name = "row_label", nullable = false, length = 2)
    private String rowLabel;

    @Column(name = "seat_number", nullable = false)
    private int number;

    @Column(name = "grid_row", nullable = false)
    private int gridRow;

    @Column(name = "grid_col", nullable = false)
    private int gridCol;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SeatCategory category;

    /** For JPA only. */
    protected Seat() {
    }

    public Seat(String rowLabel, int number, int gridRow, int gridCol, SeatCategory category) {
        this.rowLabel = rowLabel;
        this.number = number;
        this.gridRow = gridRow;
        this.gridCol = gridCol;
        this.category = category;
    }

    /** The seat's public id, e.g. {@code "A7"}. */
    public String getSeatId() {
        return rowLabel + number;
    }

    public String getRowLabel() {
        return rowLabel;
    }

    public int getNumber() {
        return number;
    }

    public int getGridRow() {
        return gridRow;
    }

    public int getGridCol() {
        return gridCol;
    }

    public SeatCategory getCategory() {
        return category;
    }
}
