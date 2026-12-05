package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieFiltersResponse;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * {@code GET /api/v1/movies/filters}: the browse page's options come from the data, so the frontend hard-codes no list.
 * The tests share one database with other ITs, so they assert on their own unique values (and on order and distinctness
 * of the whole lists), never on exact list contents.
 */
class MovieFiltersIT extends AbstractIntegrationTest {

    private MovieFiltersResponse filters() {
        return client.get().uri("/api/v1/movies/filters") // no token: browsing is public
                .exchange()
                .expectStatus().isOk()
                .expectBody(MovieFiltersResponse.class).returnResult().getResponseBody();
    }

    @Test
    void citiesComeFromTheatresOnceIgnoringCase() {
        String city = "Filtercity" + unique();
        createTheatre(city);
        createTheatre(city.toUpperCase(Locale.ROOT)); // same city, other spelling

        List<String> cities = filters().cities();

        assertThat(cities).filteredOn(c -> c.equalsIgnoreCase(city)).hasSize(1);
        assertThat(cities).isSortedAccordingTo(String.CASE_INSENSITIVE_ORDER).doesNotHaveDuplicates();
    }

    @Test
    void genresAndLanguagesComeFromMoviesOnceIgnoringCase() {
        String language = "Lang" + unique();
        String genre = "genre-" + unique(); // stored normalised: "Genre-<suffix>" with the suffix capitalised
        createMovie(movieRequest("Movie " + unique(), language, List.of(genre, "Drama")));
        createMovie(movieRequest("Movie " + unique(), language.toLowerCase(Locale.ROOT), List.of(genre)));

        MovieFiltersResponse filters = filters();

        assertThat(filters.languages()).filteredOn(l -> l.equalsIgnoreCase(language)).hasSize(1);
        assertThat(filters.genres()).filteredOn(g -> g.equalsIgnoreCase(genre)).hasSize(1)
                .allSatisfy(g -> assertThat(g).startsWith("Genre-"));
        assertThat(filters.genres()).contains("Drama").doesNotHaveDuplicates()
                .isSortedAccordingTo(Comparator.comparing((String g) -> g.toLowerCase(Locale.ROOT)));
        assertThat(filters.languages()).isSortedAccordingTo(String.CASE_INSENSITIVE_ORDER).doesNotHaveDuplicates();
    }

    @Test
    void theLiteralPathIsNotTakenForAMovieId() {
        client.get().uri("/api/v1/movies/filters").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.cities").isArray().jsonPath("$.genres").isArray()
                .jsonPath("$.languages").isArray();
    }
}
