package com.seatlock.catalog.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.catalog.domain.SeatLayoutBuilder.Cell;
import com.seatlock.catalog.domain.SeatLayoutBuilder.InvalidLayoutException;
import com.seatlock.common.catalog.SeatCategory;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SeatLayoutBuilderTest {

    private static final List<SeatCategory> TWO_ROWS = List.of(SeatCategory.SILVER, SeatCategory.GOLD);

    @Test
    void labelsRowsFromAAndNumbersSeatsLeftToRight() {
        List<Seat> seats = SeatLayoutBuilder.build(2, 3, TWO_ROWS, Set.of(), Set.of());

        assertThat(seats).extracting(Seat::getSeatId).containsExactly("A1", "A2", "A3", "B1", "B2", "B3");
        assertThat(seats).extracting(Seat::getCategory).containsExactly(
                SeatCategory.SILVER, SeatCategory.SILVER, SeatCategory.SILVER,
                SeatCategory.GOLD, SeatCategory.GOLD, SeatCategory.GOLD);
    }

    @Test
    void aislesAndGapsAreSkippedButKeepTheirGridPosition() {
        List<Seat> seats = SeatLayoutBuilder.build(2, 5, TWO_ROWS, Set.of(3), Set.of(new Cell(2, 1)));

        assertThat(seats).extracting(Seat::getSeatId).containsExactly("A1", "A2", "A3", "A4", "B1", "B2", "B3");
        Seat a3 = seats.get(2);
        assertThat(a3.getGridRow()).isEqualTo(1);
        assertThat(a3.getGridCol()).isEqualTo(4); // right of the aisle
        Seat b1 = seats.get(4);
        assertThat(b1.getGridCol()).isEqualTo(2); // B's first cell is a gap
    }

    @Test
    void lastRowIsZ() {
        List<Seat> seats = SeatLayoutBuilder.build(26, 1, Collections.nCopies(26, SeatCategory.RECLINER),
                Set.of(), Set.of());

        assertThat(seats.getLast().getSeatId()).isEqualTo("Z1");
    }

    @Test
    void rejectsInconsistentInput() {
        assertThatThrownBy(() -> SeatLayoutBuilder.build(0, 5, List.of(), Set.of(), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("rows");
        assertThatThrownBy(() -> SeatLayoutBuilder.build(27, 5, Collections.nCopies(27, SeatCategory.GOLD),
                Set.of(), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("rows");
        assertThatThrownBy(() -> SeatLayoutBuilder.build(2, 51, TWO_ROWS, Set.of(), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("cols");
        assertThatThrownBy(() -> SeatLayoutBuilder.build(3, 5, TWO_ROWS, Set.of(), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("rowCategories");
        assertThatThrownBy(() -> SeatLayoutBuilder.build(2, 5, TWO_ROWS, Set.of(6), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("aisle");
        assertThatThrownBy(() -> SeatLayoutBuilder.build(2, 5, TWO_ROWS, Set.of(), Set.of(new Cell(3, 1))))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("gap");
    }

    @Test
    void rejectsALayoutWithoutSeats() {
        assertThatThrownBy(() -> SeatLayoutBuilder.build(1, 2, List.of(SeatCategory.GOLD), Set.of(1, 2), Set.of()))
                .isInstanceOf(InvalidLayoutException.class).hasMessageContaining("no seats");
    }
}
