package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.repository.ShowSeatRepository;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** {@code releaseSeats ... RETURNING seat_id} against real PostgreSQL: it reports exactly the seats it freed. */
class ShowSeatRepositoryIT extends AbstractIntegrationTest {

    @Autowired
    ShowSeatRepository showSeats;

    @Autowired
    TransactionTemplate transaction;

    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    private List<String> release(UUID holdId) {
        return transaction.execute(status -> showSeats.releaseSeats(holdId));
    }

    @Test
    void releaseReturnsTheSeatsItFreed() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse hold = hold(alice, show.showId(), "A1", "A2");

        assertThat(release(hold.holdId())).containsExactlyInAnyOrder("A1", "A2");
        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("AVAILABLE", null));
        assertThat(seatRow(show.showId(), "A2")).isEqualTo(new SeatRow("AVAILABLE", null));
        // Nothing left to free the second time
        assertThat(release(hold.holdId())).isEmpty();
    }

    /**
     * Alice's hold ran out in the seat rows and in Redis but has not been swept; Bob takes A1 over. Releasing Alice's
     * hold afterwards frees only A2, and reports only A2: A1 now belongs to Bob's hold and must stay HELD.
     */
    @Test
    void afterATakeoverOnlyTheSeatsStillHeldAreFreedAndReported() {
        ShowSeatingInfo show = catalog.newShow();
        HoldResponse aliceHold = hold(alice, show.showId(), "A1", "A2");
        // Time is up for the seat rows and the Redis locks. seat_holds.expires_at is left alone, so the scheduled
        // sweeper of this context does not pick the hold up in the middle of the test.
        jdbc.sql("UPDATE show_seats SET hold_expires_at = now() - interval '1 minute' WHERE hold_id = ?")
                .param(aliceHold.holdId()).update();
        locks.releaseQuietly(show.showId(), aliceHold.seatIds(), aliceHold.holdId());
        HoldResponse bobHold = hold(bob, show.showId(), "A1");

        assertThat(release(aliceHold.holdId())).containsExactly("A2");

        assertThat(seatRow(show.showId(), "A1")).isEqualTo(new SeatRow("HELD", bobHold.holdId()));
        assertThat(seatRow(show.showId(), "A2")).isEqualTo(new SeatRow("AVAILABLE", null));
    }

    /** It only ever runs as part of a hold's status change, never in a transaction of its own. */
    @Test
    void releaseNeedsTheCallersTransaction() {
        assertThatThrownBy(() -> showSeats.releaseSeats(UUID.randomUUID()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }
}
