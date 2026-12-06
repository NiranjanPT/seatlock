package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Movie search, details and admin CRUD over real HTTP against PostgreSQL. */
class MovieApiIT extends AbstractIntegrationTest {

    private static final ParameterizedTypeReference<PageResponse<MovieSummaryResponse>> PAGE =
            new ParameterizedTypeReference<>() {
            };

    private PageResponse<MovieSummaryResponse> search(String query) {
        return client.get().uri("/api/v1/movies?" + query)
                .exchange()
                .expectStatus().isOk()
                .expectBody(PAGE).returnResult().getResponseBody();
    }

    private static List<String> titles(PageResponse<MovieSummaryResponse> page) {
        return page.content().stream().map(MovieSummaryResponse::title).toList();
    }

    @Nested
    class Search {

        @Test
        void filtersByTitleSubstringIgnoringCase() {
            String tag = unique();
            createMovie(movieRequest("The " + tag + " Affair", "English", List.of("Drama")));
            createMovie(movieRequest("Something Else " + unique(), "English", List.of("Drama")));

            assertThat(titles(search("q=" + tag.toUpperCase()))).containsExactly("The " + tag + " Affair");
        }

        @Test
        void likeWildcardsInTheQueryMatchLiterally() {
            String tag = unique();
            createMovie(movieRequest("100% " + tag, "English", List.of("Drama")));
            createMovie(movieRequest("100 " + tag, "English", List.of("Drama")));

            // As a URI variable the value is fully encoded ("%" → "%25"), as a browser would send it
            PageResponse<MovieSummaryResponse> page = client.get().uri("/api/v1/movies?q={q}", "100% " + tag)
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody(PAGE).returnResult().getResponseBody();

            assertThat(titles(page)).containsExactly("100% " + tag);
        }

        @Test
        void filtersByLanguageAndGenreIgnoringCase() {
            String language = "Lang" + unique();
            String genre = "Genre" + unique();
            createMovie(movieRequest("Match " + unique(), language, List.of("Drama", genre)));
            createMovie(movieRequest("Other genre " + unique(), language, List.of("Drama")));
            createMovie(movieRequest("Other language " + unique(), "English", List.of(genre)));

            PageResponse<MovieSummaryResponse> page =
                    search("language=" + language.toUpperCase() + "&genre=" + genre.toLowerCase());

            assertThat(titles(page)).singleElement().asString().startsWith("Match ");
            assertThat(page.content().getFirst().genres()).containsExactly("Drama", genre);
        }

        @Test
        void filtersByCityAndDateThroughShows() {
            String city = "City" + unique();
            Venue venue = createVenue(city);
            MovieResponse inThreeDays = createMovie();
            MovieResponse inFiveDays = createMovie();
            createMovie(); // never shown
            createShow(inThreeDays.id(), venue.screen().id(), localTime(3, 12));
            createShow(inFiveDays.id(), venue.screen().id(), localTime(5, 12));

            assertThat(titles(search("city=" + city.toLowerCase())))
                    .containsExactlyInAnyOrder(inThreeDays.title(), inFiveDays.title());
            String day3 = LocalDate.now(CINEMA_ZONE).plusDays(3).toString();
            assertThat(titles(search("city=" + city + "&date=" + day3))).containsExactly(inThreeDays.title());
        }

        @Test
        void paginatesWithAStableOrder() {
            String language = "Lang" + unique();
            for (int i = 0; i < 5; i++) {
                createMovie(movieRequest("Paged " + i, language, List.of("Drama")));
            }

            PageResponse<MovieSummaryResponse> first = search("language=" + language + "&size=2&page=0");
            PageResponse<MovieSummaryResponse> last = search("language=" + language + "&size=2&page=2");

            assertThat(first.totalElements()).isEqualTo(5);
            assertThat(first.totalPages()).isEqualTo(3);
            assertThat(titles(first)).containsExactly("Paged 0", "Paged 1"); // same release date → by title
            assertThat(titles(last)).containsExactly("Paged 4");
        }

        @Test
        void moviesWithoutAReleaseDateComeLast() {
            String language = "Lang" + unique();
            createMovie(new MovieRequest("Undated", null, language, List.of("Drama"), 100, null, null));
            createMovie(new MovieRequest("Older", null, language, List.of("Drama"), 100, null, LocalDate.of(2025, 1, 1)));
            createMovie(new MovieRequest("Newer", null, language, List.of("Drama"), 100, null, LocalDate.of(2026, 1, 1)));

            assertThat(titles(search("language=" + language))).containsExactly("Newer", "Older", "Undated");
        }

        @Test
        void overlongTextFiltersReturn400() {
            String tooLong = "x".repeat(101);

            client.get().uri("/api/v1/movies?q={q}", tooLong)
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.q").exists();
            client.get().uri("/api/v1/movies/{id}/shows?city={c}", UUID.randomUUID(), tooLong)
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.errors.city").exists();
            // 100 characters are still fine
            client.get().uri("/api/v1/movies?city={c}", "x".repeat(100)).exchange().expectStatus().isOk();
        }

        @Test
        void pageSizeAbove50Returns400() {
            client.get().uri("/api/v1/movies?size=500")
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.size").exists();
        }
    }

    @Nested
    class Details {

        @Test
        void returnsTheMovie() {
            MovieResponse created = createMovie(new MovieRequest("Details " + unique(), "Long text.", "Hindi",
                    List.of("sci-fi", "SCI-FI", "comedy"), 150, "UA", LocalDate.of(2026, 12, 1)));

            client.get().uri("/api/v1/movies/{id}", created.id())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.title").isEqualTo(created.title())
                    .jsonPath("$.description").isEqualTo("Long text.")
                    .jsonPath("$.genres").isEqualTo(List.of("Sci-Fi", "Comedy")) // normalised, deduplicated
                    .jsonPath("$.durationMinutes").isEqualTo(150)
                    .jsonPath("$.releaseDate").isEqualTo("2026-12-01");
        }

        @Test
        void unknownMovieReturns404Problem() {
            UUID id = UUID.randomUUID();
            client.get().uri("/api/v1/movies/{id}", id)
                    .exchange()
                    .expectStatus().isNotFound()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found")
                    .jsonPath("$.detail").isEqualTo("Movie " + id + " not found");
        }

        @Test
        void malformedIdReturns400() {
            client.get().uri("/api/v1/movies/not-a-uuid")
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
        }
    }

    @Nested
    class AdminWrites {

        @Test
        void invalidBodyReturns400WithAnErrorPerField() {
            client.post().uri("/api/v1/movies")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new MovieRequest(" ", null, "", List.of(), 0, null, null))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.title").exists()
                    .jsonPath("$.errors.language").exists()
                    .jsonPath("$.errors.genres").exists()
                    .jsonPath("$.errors.durationMinutes").exists();
        }

        /** The server enforces the genre limits itself (10 genres, 30 characters each), whatever the UI allows. */
        @Test
        void oversizedGenresReturn400AndTheLimitsThemselvesAreAccepted() {
            List<String> elevenGenres = IntStream.rangeClosed(1, 11).mapToObj(i -> "Genre" + i).toList();
            postMovie(movieRequest("Too many " + unique(), "English", elevenGenres))
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.genres").exists();

            postMovie(movieRequest("Too long " + unique(), "English", List.of("Drama", "x".repeat(31))))
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors['genres[1]']").exists();

            List<String> atTheLimit = IntStream.rangeClosed(1, 10)
                    .mapToObj(i -> (char) ('a' + i) + "x".repeat(29)).toList();
            postMovie(movieRequest("At the limit " + unique(), "English", atTheLimit))
                    .expectStatus().isCreated();
        }

        private RestTestClient.ResponseSpec postMovie(MovieRequest request) {
            return client.post().uri("/api/v1/movies")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange();
        }

        @Test
        void updateReplacesTheMovie() {
            MovieResponse created = createMovie();

            client.put().uri("/api/v1/movies/{id}", created.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(movieRequest("Renamed", "Tamil", List.of("Action")))
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.title").isEqualTo("Renamed")
                    .jsonPath("$.language").isEqualTo("Tamil");
        }

        @Test
        void durationOfAMovieWithShowsCannotChange() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            UUID showId = createShow(movie.id(), venue.screen().id(), localTime(2, 10)).id();

            client.put().uri("/api/v1/movies/{id}", movie.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(withDuration(movie, 180))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:duration-locked");

            // The show still ends 120 minutes after it starts
            ShowDetailsResponse show = client.get().uri("/api/v1/shows/{id}", showId)
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody(ShowDetailsResponse.class).returnResult().getResponseBody();
            assertThat(show.endTime()).isEqualTo(localTime(2, 12));
        }

        @Test
        void otherFieldsOfAMovieWithShowsCanStillChange() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            client.put().uri("/api/v1/movies/{id}", movie.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new MovieRequest("New title", null, "Hindi", List.of("Comedy"), 120, "A", null))
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.title").isEqualTo("New title");
        }

        @Test
        void durationOfAMovieWithoutShowsCanChange() {
            MovieResponse movie = createMovie();

            client.put().uri("/api/v1/movies/{id}", movie.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(withDuration(movie, 180))
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.durationMinutes").isEqualTo(180);
        }

        private MovieRequest withDuration(MovieResponse movie, int minutes) {
            return new MovieRequest(movie.title(), movie.description(), movie.language(), movie.genres(), minutes,
                    movie.rating(), movie.releaseDate());
        }

        @Test
        void deleteRemovesAnUnusedMovie() {
            MovieResponse created = createMovie();

            client.delete().uri("/api/v1/movies/{id}", created.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isNoContent();
            client.get().uri("/api/v1/movies/{id}", created.id()).exchange().expectStatus().isNotFound();
        }

        @Test
        void deletingAMovieWithShowsReturns409() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            client.delete().uri("/api/v1/movies/{id}", movie.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:resource-in-use");
        }
    }
}
