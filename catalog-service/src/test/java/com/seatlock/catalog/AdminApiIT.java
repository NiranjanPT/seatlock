package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.AdminOverviewResponse;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ShowResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;

/** The admin UI's reads: overview counts and the show list with its filters (P11). */
class AdminApiIT extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void overviewCountsFollowTheFirstRunSteps() {
        AdminOverviewResponse before = overview();

        Venue venue = createVenue("City" + unique()); // theatre + screen + layout
        createScreen(venue.theatre().id());           // a second screen, without a layout
        MovieResponse movie = createMovie();           // no poster
        createShow(movie.id(), venue.screen().id(), localTime(3, 10));

        AdminOverviewResponse after = overview();
        assertThat(after.theatres() - before.theatres()).isEqualTo(1);
        assertThat(after.screens() - before.screens()).isEqualTo(2);
        assertThat(after.screensWithLayout() - before.screensWithLayout()).isEqualTo(1);
        assertThat(after.movies() - before.movies()).isEqualTo(1);
        assertThat(after.moviesWithPoster() - before.moviesWithPoster()).isZero();
        assertThat(after.shows() - before.shows()).isEqualTo(1);
        assertThat(after.upcomingShows() - before.upcomingShows()).isEqualTo(1);
    }

    @Test
    void showListIncludesPastShowsInStartOrderWithNames() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        ShowResponse later = createShow(movie.id(), venue.screen().id(), localTime(4, 18));
        ShowResponse sooner = createShow(movie.id(), venue.screen().id(), localTime(2, 10));
        UUID past = insertPastShow(movie.id(), venue.screen().id());

        client.get().uri("/api/v1/admin/shows?movieId={m}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.totalElements").isEqualTo(3)
                .jsonPath("$.content[*].id").isEqualTo(
                        List.of(past.toString(), sooner.id().toString(), later.id().toString()))
                .jsonPath("$.content[1].movieTitle").isEqualTo(movie.title())
                .jsonPath("$.content[1].theatreId").isEqualTo(venue.theatre().id().toString())
                .jsonPath("$.content[1].theatreName").isEqualTo(venue.theatre().name())
                .jsonPath("$.content[1].city").isEqualTo(venue.theatre().city())
                .jsonPath("$.content[1].screenName").isEqualTo(venue.screen().name())
                .jsonPath("$.content[1].endTime").isEqualTo(sooner.endTime().toString())
                .jsonPath("$.content[1].prices.GOLD").isEqualTo(250.00);
    }

    @Test
    void filtersCombineAndSizeOneAnswersIsThisScreenLocked() {
        Venue one = createVenue("City" + unique());
        Venue other = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        createShow(movie.id(), one.screen().id(), localTime(2, 10));
        createShow(movie.id(), other.screen().id(), localTime(2, 10));
        createShow(movie.id(), other.screen().id(), localTime(3, 10));

        client.get().uri("/api/v1/admin/shows?theatreId={t}", other.theatre().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.totalElements").isEqualTo(2);
        // How the UI asks "does this screen have shows?" (layout-locked): one row is enough, the total says it
        client.get().uri("/api/v1/admin/shows?screenId={s}&size=1", other.screen().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange().expectStatus().isOk()
                .expectBody()
                .jsonPath("$.content.length()").isEqualTo(1)
                .jsonPath("$.totalElements").isEqualTo(2)
                .jsonPath("$.totalPages").isEqualTo(2);
        client.get().uri("/api/v1/admin/shows?movieId={m}&screenId={s}", movie.id(), one.screen().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.totalElements").isEqualTo(1);
        client.get().uri("/api/v1/admin/shows?screenId={s}", createVenue("City" + unique()).screen().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.totalElements").isEqualTo(0);
    }

    /** from/to are inclusive dates in the cinemas' zone: a 00:30 IST show is on its IST date, not the UTC one. */
    @Test
    void dateRangeIsInclusiveInTheCinemaZone() {
        Venue venue = createVenue("City" + unique());
        MovieResponse movie = createMovie();
        LocalDate day = LocalDate.now(CINEMA_ZONE).plusDays(5);
        Instant halfPastMidnight = day.atTime(LocalTime.of(0, 30)).atZone(CINEMA_ZONE).toInstant();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), halfPastMidnight);

        assertThat(countShows(movie.id(), day, day)).isEqualTo(1);
        assertThat(countShows(movie.id(), day.minusDays(1), day.minusDays(1))).isZero(); // the UTC date
        assertThat(countShows(movie.id(), day.minusDays(3), null)).isEqualTo(1);
        assertThat(countShows(movie.id(), null, day.minusDays(1))).isZero();
        assertThat(show.startTime()).isEqualTo(halfPastMidnight);
    }

    @Test
    void fromAfterToIs400() {
        client.get().uri("/api/v1/admin/shows?from=2026-12-10&to=2026-12-09")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-period");
        client.get().uri("/api/v1/admin/shows?size=101")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.size").exists();
    }

    @Test
    void adminReadsNeedTheAdminRole() {
        for (String uri : List.of("/api/v1/admin/overview", "/api/v1/admin/shows")) {
            client.get().uri(uri).exchange().expectStatus().isUnauthorized();
            client.get().uri(uri).header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                    .exchange()
                    .expectStatus().isForbidden()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:forbidden");
        }
    }

    // ---------------------------------------------------------------- helpers

    private AdminOverviewResponse overview() {
        return client.get().uri("/api/v1/admin/overview")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(AdminOverviewResponse.class).returnResult().getResponseBody();
    }

    private long countShows(UUID movieId, LocalDate from, LocalDate to) {
        StringBuilder uri = new StringBuilder("/api/v1/admin/shows?movieId=" + movieId);
        if (from != null) {
            uri.append("&from=").append(from);
        }
        if (to != null) {
            uri.append("&to=").append(to);
        }
        return totalElements(uri.toString());
    }

    private long totalElements(String uri) {
        var body = client.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(TotalOnly.class).returnResult().getResponseBody();
        return body == null ? -1 : body.totalElements();
    }

    private record TotalOnly(long totalElements) {
    }

    /** Straight SQL: the API refuses to schedule a show in the past. */
    private UUID insertPastShow(UUID movieId, UUID screenId) {
        UUID id = UUID.randomUUID();
        Instant start = Instant.now().minusSeconds(86_400);
        jdbc.update("""
                insert into shows (id, movie_id, screen_id, start_time, end_time, created_at, updated_at, version)
                values (?, ?, ?, ?, ?, now(), now(), 0)""",
                id, movieId, screenId, Timestamp.from(start), Timestamp.from(start.plusSeconds(7200)));
        return id;
    }
}
