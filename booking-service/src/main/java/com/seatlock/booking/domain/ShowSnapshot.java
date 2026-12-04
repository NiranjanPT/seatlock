package com.seatlock.booking.domain;

import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.Instant;
import java.util.UUID;

/**
 * The show details copied onto a booking at checkout (from catalog's seating info), so events, emails, cancellation
 * and analytics never call catalog again. Also immune to later catalog edits: a ticket keeps saying what was sold.
 */
public record ShowSnapshot(UUID movieId, String movieTitle, String theatreName, String screenName, String city,
        Instant startTime) {

    public static ShowSnapshot of(ShowSeatingInfo seating) {
        return new ShowSnapshot(seating.movieId(), seating.movieTitle(), seating.theatreName(), seating.screenName(),
                seating.city(), seating.startTime());
    }
}
