package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * The contract booking-service depends on (decision 4): deserialised into the shared {@code common} record, exactly as
 * booking will do it.
 */
class InternalShowApiIT extends AbstractIntegrationTest {

    @Test
    void returnsSeatsWithStableIdsAndPricesPerCategory() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));

        ShowSeatingInfo info = client.get().uri("/internal/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(ShowSeatingInfo.class).returnResult().getResponseBody();

        assertThat(info).isNotNull();
        assertThat(info.showId()).isEqualTo(show.id());
        assertThat(info.movieId()).isEqualTo(movie.id());
        assertThat(info.theatreId()).isEqualTo(venue.theatre().id());
        assertThat(info.screenId()).isEqualTo(venue.screen().id());
        assertThat(info.movieTitle()).isEqualTo(movie.title());
        assertThat(info.theatreName()).isEqualTo(venue.theatre().name());
        assertThat(info.city()).isEqualTo(venue.theatre().city());
        assertThat(info.screenName()).isEqualTo(venue.screen().name());
        assertThat(info.startTime()).isEqualTo(show.startTime());
        assertThat(info.endTime()).isEqualTo(show.endTime());
        assertThat(info.seats()).hasSize(12)
                .extracting(SeatInfo::seatId)
                .containsExactly("A1", "A2", "A3", "A4", "B1", "B2", "B3", "B4", "C1", "C2", "C3", "C4");
        assertThat(info.seats().get(2)).isEqualTo(new SeatInfo("A3", "A", 3, 1, 4, SeatCategory.SILVER));
        assertThat(info.prices()).containsEntry(SeatCategory.RECLINER, new BigDecimal("400.00"));
    }

    @Test
    void unknownShowReturns404() {
        client.get().uri("/internal/v1/shows/{id}", java.util.UUID.randomUUID())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .exchange()
                .expectStatus().isNotFound();
    }
}
