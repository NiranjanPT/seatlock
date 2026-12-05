package com.seatlock.catalog.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.SeatLayoutResponse;
import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.catalog.api.dto.TheatreDetailsResponse;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Seat;
import com.seatlock.catalog.domain.SeatLayout;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The MapStruct mappers, wired exactly as in the application (componentModel SPRING), but in a tiny context with
 * only the generated mapper classes: no database, no web server.
 */
@SpringJUnitConfig(classes = {MovieMapperImpl.class, TheatreMapperImpl.class, ShowMapperImpl.class})
class MapperTest {

    @Autowired
    private MovieMapper movieMapper;
    @Autowired
    private TheatreMapper theatreMapper;
    @Autowired
    private ShowMapper showMapper;

    private Movie movie;
    private Theatre theatre;
    private Screen screen;
    private SeatLayout layout;
    private Show show;

    @BeforeEach
    void setUp() {
        movie = withId(new Movie("Orbit", "Space.", "English", List.of("Sci-Fi", "Drama"), 128, "UA",
                LocalDate.of(2026, 11, 28)));
        theatre = withId(new Theatre("Garden City Cinemas", "Bengaluru", "100 Feet Road"));
        screen = withId(new Screen(theatre, "Audi 1"));
        layout = new SeatLayout(screen, 2, 3, List.of(
                new Seat("A", 1, 1, 1, SeatCategory.SILVER), new Seat("A", 2, 1, 3, SeatCategory.SILVER),
                new Seat("B", 1, 2, 1, SeatCategory.GOLD)));
        show = withId(new Show(movie, screen, Instant.parse("2026-12-10T08:30:00Z"),
                Map.of(SeatCategory.GOLD, new BigDecimal("250.00"), SeatCategory.SILVER, new BigDecimal("150.00"))));
    }

    private static <T> T withId(T entity) {
        ReflectionTestUtils.setField(entity, "id", UUID.randomUUID());
        return entity;
    }

    @Test
    void movieToResponseAndSummary() {
        MovieResponse response = movieMapper.toResponse(movie);
        MovieSummaryResponse summary = movieMapper.toSummary(movie);

        assertThat(response).isEqualTo(new MovieResponse(movie.getId(), "Orbit", "Space.", "English",
                List.of("Sci-Fi", "Drama"), 128, "UA", LocalDate.of(2026, 11, 28), null));
        assertThat(summary.id()).isEqualTo(movie.getId());
        assertThat(summary.title()).isEqualTo("Orbit");
        assertThat(summary.posterUrl()).isNull();
    }

    @Test
    void posterUrlIsTheStableRedirectPathVersionedByThePosterObject() {
        movie.setPosterKey("movies/" + movie.getId() + "/0193c6a2-7f7e-7a3b-9c1d-2e5f6a7b8c9d.png");

        String expected = "/api/v1/movies/" + movie.getId() + "/poster?v=0193c6a2-7f7e-7a3b-9c1d-2e5f6a7b8c9d";
        assertThat(movieMapper.toResponse(movie).posterUrl()).isEqualTo(expected);
        assertThat(movieMapper.toSummary(movie).posterUrl()).isEqualTo(expected);
    }

    @Test
    void theatreWithScreens() {
        TheatreDetailsResponse details = theatreMapper.toDetails(theatre, List.of(screen));

        assertThat(details.id()).isEqualTo(theatre.getId());
        assertThat(details.city()).isEqualTo("Bengaluru");
        assertThat(details.screens()).singleElement()
                .satisfies(s -> assertThat(s.name()).isEqualTo("Audi 1"));
    }

    @Test
    void layoutUsesSeatLabelsAsIds() {
        SeatLayoutResponse response = showMapper.toLayoutResponse(layout);

        assertThat(response.rows()).isEqualTo(2);
        assertThat(response.cols()).isEqualTo(3);
        assertThat(response.seatCount()).isEqualTo(3);
        assertThat(response.seats().get(1)).isEqualTo(new SeatInfo("A2", "A", 2, 1, 3, SeatCategory.SILVER));
    }

    @Test
    void showDetailsNestMovieVenueAndSortedPrices() {
        ShowDetailsResponse details = showMapper.toDetails(show, layout);

        assertThat(details.id()).isEqualTo(show.getId());
        assertThat(details.endTime()).isEqualTo(Instant.parse("2026-12-10T10:38:00Z"));
        assertThat(details.movie().title()).isEqualTo("Orbit");
        assertThat(details.theatre().name()).isEqualTo("Garden City Cinemas");
        assertThat(details.screen().id()).isEqualTo(screen.getId());
        assertThat(details.layout().seatCount()).isEqualTo(3);
        assertThat(details.prices().keySet()).containsExactly(SeatCategory.SILVER, SeatCategory.GOLD);
    }

    @Test
    void seatingInfoForBooking() {
        ShowSeatingInfo info = showMapper.toSeatingInfo(show, layout);

        assertThat(info.showId()).isEqualTo(show.getId());
        assertThat(info.movieId()).isEqualTo(movie.getId());
        assertThat(info.theatreId()).isEqualTo(theatre.getId());
        assertThat(info.screenId()).isEqualTo(screen.getId());
        assertThat(info.movieTitle()).isEqualTo("Orbit");
        assertThat(info.theatreName()).isEqualTo("Garden City Cinemas");
        assertThat(info.city()).isEqualTo(theatre.getCity());
        assertThat(info.screenName()).isEqualTo(screen.getName());
        assertThat(info.seats()).extracting(SeatInfo::seatId).containsExactly("A1", "A2", "B1");
        assertThat(info.prices()).containsEntry(SeatCategory.GOLD, new BigDecimal("250.00"));
    }
}
