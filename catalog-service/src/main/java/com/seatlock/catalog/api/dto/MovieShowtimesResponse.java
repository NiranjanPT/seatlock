package com.seatlock.catalog.api.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** A movie's upcoming shows on one day, grouped by theatre (theatres ordered by city, then name). */
public record MovieShowtimesResponse(UUID movieId, LocalDate date, List<TheatreShowtimes> theatres) {

    public record TheatreShowtimes(TheatreResponse theatre, List<ShowtimeResponse> shows) {
    }
}
