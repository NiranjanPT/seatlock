package com.seatlock.catalog.domain;

import com.seatlock.common.catalog.SeatCategory;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.UuidGenerator;

/**
 * The seat map of one screen: a grid of {@code rowCount × colCount} cells, some of which are seats. Built by
 * {@link SeatLayoutBuilder}. A layout is replaced as a whole, never edited seat by seat.
 */
@Entity
@Table(name = "seat_layouts")
public class SeatLayout {

    @Id
    @GeneratedValue
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "screen_id", nullable = false, unique = true, updatable = false)
    private Screen screen;

    @Column(name = "row_count", nullable = false)
    private int rowCount;

    @Column(name = "col_count", nullable = false)
    private int colCount;

    @ElementCollection
    @CollectionTable(name = "seats", joinColumns = @JoinColumn(name = "layout_id"))
    @OrderBy("gridRow, gridCol")
    private List<Seat> seats = new ArrayList<>();

    /** For JPA only. */
    protected SeatLayout() {
    }

    public SeatLayout(Screen screen, int rowCount, int colCount, List<Seat> seats) {
        this.screen = screen;
        this.rowCount = rowCount;
        this.colCount = colCount;
        this.seats = new ArrayList<>(seats);
    }

    /** The categories that actually occur in this layout: a show must price each of them. */
    public Set<SeatCategory> categories() {
        Set<SeatCategory> categories = EnumSet.noneOf(SeatCategory.class);
        seats.forEach(seat -> categories.add(seat.getCategory()));
        return categories;
    }

    public UUID getId() {
        return id;
    }

    public Screen getScreen() {
        return screen;
    }

    public int getRowCount() {
        return rowCount;
    }

    public int getColCount() {
        return colCount;
    }

    public List<Seat> getSeats() {
        return List.copyOf(seats);
    }
}
