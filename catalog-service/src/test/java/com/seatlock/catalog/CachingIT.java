package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieFiltersResponse;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.MovieSummaryResponse;
import com.seatlock.catalog.api.dto.PageResponse;
import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.TheatreRequest;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The Redis read cache: values are plain JSON, reads are served from the cache, admin writes evict, and a broken
 * cache entry never breaks a read.
 *
 * <p>"Served from the cache" is proven by changing the row behind the service's back with SQL: a cached read still
 * returns the old value until an API write evicts the entry.
 */
class CachingIT extends AbstractIntegrationTest {

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private JdbcTemplate jdbc;

    private String getMovieTitle(UUID id) {
        return client.get().uri("/api/v1/movies/{id}", id)
                .exchange()
                .expectStatus().isOk()
                .expectBody(MovieResponse.class).returnResult().getResponseBody().title();
    }

    @Test
    void movieDetailsAreCachedAsPlainJson() {
        MovieResponse movie = createMovie();
        getMovieTitle(movie.id());

        String json = redis.opsForValue().get("catalog::movie:v1::" + movie.id());

        assertThat(json).startsWith("{").contains("\"title\":\"" + movie.title() + "\"");
        assertThat(json).doesNotContain("@class"); // no polymorphic type info, no Java class names
        assertThat(redis.getExpire("catalog::movie:v1::" + movie.id())).isPositive(); // has a TTL
    }

    @Test
    void secondReadComesFromTheCacheUntilAnAdminWriteEvictsIt() {
        MovieResponse movie = createMovie();
        getMovieTitle(movie.id());

        jdbc.update("update movies set title = 'Changed behind the cache' where id = ?", movie.id());
        assertThat(getMovieTitle(movie.id())).isEqualTo(movie.title()); // still the cached value

        client.put().uri("/api/v1/movies/{id}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Updated through the API", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isOk();
        assertThat(getMovieTitle(movie.id())).isEqualTo("Updated through the API");
    }

    @Test
    void schedulingAShowEvictsSearchPagesAndShowtimes() {
        String city = "City" + unique();
        Venue venue = createVenue(city);
        MovieResponse movie = createMovie();
        client.get().uri("/api/v1/movies?city={c}", city).exchange()
                .expectBody().jsonPath("$.totalElements").isEqualTo(0); // cached: nothing showing yet

        createShow(movie.id(), venue.screen().id(), localTime(2, 10));

        client.get().uri("/api/v1/movies?city={c}", city).exchange()
                .expectBody().jsonPath("$.content[0].id").isEqualTo(movie.id().toString());
        // The key is compact and space-free (CacheKeys), and an upper-case city hits the same entry
        assertThat(redis.hasKey("catalog::movies:v1::q=&city=" + city.toLowerCase()
                + "&genre=&language=&date=&page=0&size=20")).isTrue();
    }

    @Test
    void titleSearchesAreNotCachedButBrowsingIs() {
        String word = "Uncached" + unique();
        String city = "City" + unique();

        client.get().uri("/api/v1/movies?q={q}", word).exchange().expectStatus().isOk();
        client.get().uri("/api/v1/movies?city={c}&genre=Drama", city).exchange().expectStatus().isOk();

        assertThat(redis.keys("catalog::movies:v1::q=" + word.toLowerCase() + "*")).isEmpty();
        assertThat(redis.hasKey("catalog::movies:v1::q=&city=" + city.toLowerCase()
                + "&genre=Drama&language=&date=&page=0&size=20")).isTrue();
    }

    @Test
    void showtimesWithoutADateAreCachedUnderTodaysDate() {
        MovieResponse movie = createMovie();
        LocalDate before = LocalDate.now(CINEMA_ZONE);

        client.get().uri("/api/v1/movies/{id}/shows", movie.id()).exchange().expectStatus().isOk();

        LocalDate after = LocalDate.now(CINEMA_ZONE); // the same, unless the request crossed midnight
        assertThat(redis.hasKey("catalog::movie-shows:v1::" + movie.id() + "&city=&date=" + before)
                || redis.hasKey("catalog::movie-shows:v1::" + movie.id() + "&city=&date=" + after)).isTrue();
        assertThat(redis.hasKey("catalog::movie-shows:v1::" + movie.id() + "&city=&date=")).isFalse();
    }

    @Test
    void reschedulingEvictsShowDetailsAndBookingsSeatingInfo() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));
        client.get().uri("/api/v1/shows/{id}", show.id()).exchange().expectStatus().isOk();
        client.get().uri("/internal/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken())).exchange().expectStatus().isOk();
        assertThat(redis.hasKey("catalog::show:v1::" + show.id())).isTrue();
        assertThat(redis.hasKey("catalog::show-seating:v2::" + show.id())).isTrue();

        client.put().uri("/api/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ShowRequest(movie.id(), venue.screen().id(), localTime(2, 15), ALL_PRICES))
                .exchange()
                .expectStatus().isOk();

        assertThat(redis.hasKey("catalog::show:v1::" + show.id())).isFalse();
        assertThat(redis.hasKey("catalog::show-seating:v2::" + show.id())).isFalse();
        client.get().uri("/api/v1/shows/{id}", show.id()).exchange()
                .expectBody().jsonPath("$.startTime").isEqualTo(localTime(2, 15).toString());
    }

    // ---------------------------------------------------------------- renames reach booking's seating info

    private ShowSeatingInfo seating(UUID showId) {
        return client.get().uri("/internal/v1/shows/{id}", showId)
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(ShowSeatingInfo.class).returnResult().getResponseBody();
    }

    private long moviesShowingIn(String city) {
        return client.get().uri("/api/v1/movies?city={c}", city).exchange()
                .expectStatus().isOk()
                .expectBody(new ParameterizedTypeReference<PageResponse<MovieSummaryResponse>>() { })
                .returnResult().getResponseBody().totalElements();
    }

    @Test
    void editingATheatreRefreshesSeatingInfoAndCitySearches() {
        String oldCity = "City" + unique();
        String newCity = "City" + unique();
        Venue venue = createVenue(oldCity);
        ShowResponse show = createShow(createMovie().id(), venue.screen().id(), localTime(2, 10));
        assertThat(seating(show.id()).theatreName()).isEqualTo(venue.theatre().name()); // cached
        assertThat(moviesShowingIn(oldCity)).isEqualTo(1);                            // cached
        assertThat(moviesShowingIn(newCity)).isZero();                                // cached

        client.put().uri("/api/v1/theatres/{id}", venue.theatre().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Renamed theatre", newCity, "2 New Street"))
                .exchange()
                .expectStatus().isOk();

        ShowSeatingInfo after = seating(show.id());
        assertThat(after.theatreName()).isEqualTo("Renamed theatre");
        assertThat(after.city()).isEqualTo(newCity);
        assertThat(moviesShowingIn(oldCity)).isZero();
        assertThat(moviesShowingIn(newCity)).isEqualTo(1);
    }

    @Test
    void renamingAScreenRefreshesSeatingInfo() {
        Venue venue = createVenue("City" + unique());
        ShowResponse show = createShow(createMovie().id(), venue.screen().id(), localTime(2, 10));
        assertThat(seating(show.id()).screenName()).isEqualTo(venue.screen().name()); // cached

        client.put().uri("/api/v1/theatres/{t}/screens/{s}", venue.theatre().id(), venue.screen().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ScreenRequest("Renamed " + unique()))
                .exchange()
                .expectStatus().isOk();

        assertThat(seating(show.id()).screenName()).startsWith("Renamed ");
    }

    @Test
    void updatingAMovieRefreshesSeatingInfo() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));
        assertThat(seating(show.id()).movieTitle()).isEqualTo(movie.title()); // cached

        client.put().uri("/api/v1/movies/{id}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Retitled " + unique(), "English", List.of("Drama")))
                .exchange()
                .expectStatus().isOk();

        assertThat(seating(show.id()).movieTitle()).startsWith("Retitled ");
    }

    @Test
    void anUnreadableCacheEntryFallsBackToTheDatabase() {
        MovieResponse movie = createMovie();
        redis.opsForValue().set("catalog::movie:v1::" + movie.id(), "this is not JSON");

        // The deserialization error is logged by LoggingCacheErrorHandler and treated as a cache miss
        assertThat(getMovieTitle(movie.id())).isEqualTo(movie.title());
    }

    /**
     * Decision 9: an entry from before the version bump (P5 deploy note: seating without names) sits under the old,
     * unversioned key and is never read. The new version reads and writes only its own key.
     */
    @Test
    void entriesOfAnOlderCacheVersionAreNeverRead() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(3, 10));
        redis.opsForValue().set("catalog::show-seating::" + show.id(), "{\"showId\":\"" + show.id() + "\"}");

        client.get().uri("/internal/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken())).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.movieTitle").isEqualTo(movie.title());

        assertThat(redis.hasKey("catalog::show-seating:v2::" + show.id())).isTrue();
    }

    // ---------------------------------------------------------------- filter options (one key, evicted by writes)

    private MovieFiltersResponse filters() {
        return client.get().uri("/api/v1/movies/filters").exchange()
                .expectStatus().isOk()
                .expectBody(MovieFiltersResponse.class).returnResult().getResponseBody();
    }

    @Test
    void filterOptionsAreCachedUnderOneVersionedKeyWithATtl() {
        filters();

        String json = redis.opsForValue().get("catalog::movie-filters:v1::all");

        assertThat(json).startsWith("{").contains("\"cities\":[").doesNotContain("@class");
        assertThat(redis.getExpire("catalog::movie-filters:v1::all")).isPositive();
    }

    @Test
    void movieAndTheatreWritesEvictTheFilterOptions() {
        filters(); // cached

        String language = "Evictlang" + unique();
        createMovie(movieRequest("Movie " + unique(), language, List.of("Drama")));
        assertThat(filters().languages()).contains(language);

        String city = "Evictcity" + unique();
        TheatreResponse theatre = createTheatre(city);
        assertThat(filters().cities()).contains(city);

        client.delete().uri("/api/v1/theatres/{id}", theatre.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isNoContent();
        assertThat(filters().cities()).doesNotContain(city);
    }
}
