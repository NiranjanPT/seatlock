package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.SeatLayoutRequest;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Theatres, screens, the seat-layout builder and show scheduling, with their business rules. */
class TheatreShowApiIT extends AbstractIntegrationTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Nested
    class Theatres {

        @Test
        void listsTheatresOfACityIgnoringCase() {
            String city = "City" + unique();
            TheatreResponse theatre = createTheatre(city);
            createTheatre("Elsewhere" + unique());

            client.get().uri("/api/v1/theatres?city={c}", city.toUpperCase())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.length()").isEqualTo(1)
                    .jsonPath("$[0].id").isEqualTo(theatre.id().toString());
        }

        @Test
        void detailsIncludeScreens() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());

            client.get().uri("/api/v1/theatres/{id}", theatre.id())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.screens[0].id").isEqualTo(screen.id().toString())
                    .jsonPath("$.screens[0].name").isEqualTo(screen.name());
        }

        @Test
        void deletingATheatreWithScreensReturns409() {
            TheatreResponse theatre = createTheatre("City" + unique());
            createScreen(theatre.id());

            client.delete().uri("/api/v1/theatres/{id}", theatre.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:resource-in-use");
        }

        @Test
        void duplicateScreenNameIgnoringCaseReturns409() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());

            client.post().uri("/api/v1/theatres/{id}/screens", theatre.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ScreenRequest(screen.name().toUpperCase()))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:duplicate-screen");
        }

        @Test
        void screenOfAnotherTheatreIsNotFound() {
            TheatreResponse one = createTheatre("City" + unique());
            TheatreResponse other = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(one.id());

            client.get().uri("/api/v1/theatres/{t}/screens/{s}/layout", other.id(), screen.id())
                    .exchange()
                    .expectStatus().isNotFound();
        }
    }

    @Nested
    class SeatLayouts {

        @Test
        void builderLabelsRowsAndNumbersSeatsAcrossTheAisle() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());
            putLayout(theatre.id(), screen.id(), new SeatLayoutRequest(2, 5,
                    List.of(SeatCategory.GOLD, SeatCategory.RECLINER), Set.of(3),
                    List.of(new SeatLayoutRequest.Cell(2, 5))));

            client.get().uri("/api/v1/theatres/{t}/screens/{s}/layout", theatre.id(), screen.id())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.rows").isEqualTo(2)
                    .jsonPath("$.cols").isEqualTo(5)
                    .jsonPath("$.seatCount").isEqualTo(7)
                    .jsonPath("$.seats[*].seatId").isEqualTo(List.of("A1", "A2", "A3", "A4", "B1", "B2", "B3"))
                    .jsonPath("$.seats[2].gridCol").isEqualTo(4) // A3 sits right of the aisle
                    .jsonPath("$.seats[4].category").isEqualTo("RECLINER");
        }

        @Test
        void layoutCanBeReplacedWhileTheScreenHasNoShows() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());
            putLayout(theatre.id(), screen.id(), smallLayout());
            putLayout(theatre.id(), screen.id(), new SeatLayoutRequest(1, 4, List.of(SeatCategory.SILVER),
                    Set.of(), List.of()));

            client.get().uri("/api/v1/theatres/{t}/screens/{s}/layout", theatre.id(), screen.id())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.seatCount").isEqualTo(4);
        }

        @Test
        void layoutIsLockedOnceTheScreenHasShows() {
            Venue venue = createVenue("City" + unique());
            createShow(createMovie().id(), venue.screen().id(), localTime(2, 10));

            client.put().uri("/api/v1/theatres/{t}/screens/{s}/layout", venue.theatre().id(), venue.screen().id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(smallLayout())
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:layout-locked");
        }

        @Test
        void inconsistentLayoutReturns400() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());

            client.put().uri("/api/v1/theatres/{t}/screens/{s}/layout", theatre.id(), screen.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SeatLayoutRequest(3, 5, List.of(SeatCategory.SILVER), Set.of(), List.of()))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-layout");
        }

        @Test
        void tooManyRowsFailsFieldValidation() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());

            client.put().uri("/api/v1/theatres/{t}/screens/{s}/layout", theatre.id(), screen.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new SeatLayoutRequest(27, 5, List.of(SeatCategory.SILVER), Set.of(), List.of()))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.rows").exists();
        }
    }

    @Nested
    class Shows {

        @Test
        void endTimeFollowsTheMovieDuration() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie(); // 120 minutes
            Instant start = localTime(2, 10);

            ShowResponse show = createShow(movie.id(), venue.screen().id(), start);

            assertThat(show.startTime()).isEqualTo(start);
            assertThat(show.endTime()).isEqualTo(start.plusSeconds(120 * 60));
            assertThat(show.prices()).containsOnlyKeys(SeatCategory.SILVER, SeatCategory.GOLD, SeatCategory.RECLINER);
        }

        @Test
        void overlappingShowOnTheSameScreenReturns409() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            ShowResponse existing = createShow(movie.id(), venue.screen().id(), localTime(2, 10)); // 10:00-12:00

            client.post().uri("/api/v1/shows")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(movie.id(), venue.screen().id(), localTime(2, 11), ALL_PRICES))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:show-overlap")
                    // The show in the way, so the admin UI can name it
                    .jsonPath("$.conflictingShow.id").isEqualTo(existing.id().toString())
                    .jsonPath("$.conflictingShow.movieTitle").isEqualTo(movie.title())
                    .jsonPath("$.conflictingShow.startTime").isEqualTo(existing.startTime().toString())
                    .jsonPath("$.conflictingShow.endTime").isEqualTo(existing.endTime().toString());

            // Back-to-back is fine: ranges are half-open [start, end)
            createShow(movie.id(), venue.screen().id(), localTime(2, 12));
        }

        @Test
        void reschedulingDoesNotConflictWithItself() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            client.put().uri("/api/v1/shows/{id}", show.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(movie.id(), venue.screen().id(), localTime(2, 11), ALL_PRICES))
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.startTime").isEqualTo(localTime(2, 11).toString());
        }

        @Test
        void aShowKeepsItsScreenAndMovie() {
            Venue venue = createVenue("City" + unique());
            Venue otherVenue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            for (ShowRequest change : List.of(
                    new ShowRequest(movie.id(), otherVenue.screen().id(), localTime(2, 10), ALL_PRICES),
                    new ShowRequest(createMovie().id(), venue.screen().id(), localTime(2, 10), ALL_PRICES))) {
                client.put().uri("/api/v1/shows/{id}", show.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(change)
                        .exchange()
                        .expectStatus().isEqualTo(409)
                        .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:show-locked");
            }
        }

        @Test
        void aShowThatHasStartedCanNeitherChangeNorBeDeleted() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            // Straight SQL: the API refuses to schedule a show in the past
            UUID showId = UUID.randomUUID();
            Instant start = Instant.now().minusSeconds(600);
            jdbc.update("""
                    insert into shows (id, movie_id, screen_id, start_time, end_time, created_at, updated_at, version)
                    values (?, ?, ?, ?, ?, now(), now(), 0)""",
                    showId, movie.id(), venue.screen().id(), Timestamp.from(start),
                    Timestamp.from(start.plusSeconds(7200)));

            client.put().uri("/api/v1/shows/{id}", showId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(movie.id(), venue.screen().id(), localTime(2, 10), ALL_PRICES))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:show-started");
            client.delete().uri("/api/v1/shows/{id}", showId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:show-started");
        }

        /** A stuck transaction holding the screen row makes scheduling fail fast with 409, not hang. */
        @Test
        void aScreenLockedByAnotherTransactionGives409AfterTheLockTimeout() throws Exception {
            Venue venue = createVenue("City" + unique());
            UUID movieId = createMovie().id();
            CountDownLatch locked = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            Thread holder = Thread.ofVirtual().start(() -> tx.executeWithoutResult(status -> {
                jdbc.queryForList("select id from screens where id = ? for update", venue.screen().id());
                locked.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            try {
                assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
                long start = System.nanoTime();

                client.post().uri("/api/v1/shows")
                        .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new ShowRequest(movieId, venue.screen().id(), localTime(2, 10), ALL_PRICES))
                        .exchange()
                        .expectStatus().isEqualTo(409)
                        .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:concurrent-update");

                assertThat(Duration.ofNanos(System.nanoTime() - start)).as("gave up after lock_timeout (3 s)")
                        .isBetween(Duration.ofSeconds(2), Duration.ofSeconds(10));
            } finally {
                release.countDown();
                holder.join();
            }
            // Once the lock is gone, the same request works
            createShow(movieId, venue.screen().id(), localTime(2, 10));
        }

        @Test
        void databaseRejectsOverlapsEvenWithoutTheServiceCheck() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            createShow(movie.id(), venue.screen().id(), localTime(2, 10));
            Instant start = localTime(2, 11);

            // Straight SQL, bypassing ShowService: the EXCLUDE constraint is the last line of defence
            assertThatThrownBy(() -> jdbc.update("""
                    insert into shows (id, movie_id, screen_id, start_time, end_time, created_at, updated_at, version)
                    values (?, ?, ?, ?, ?, now(), now(), 0)""",
                    UUID.randomUUID(), movie.id(), venue.screen().id(), Timestamp.from(start),
                    Timestamp.from(start.plusSeconds(3600))))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("ex_shows_screen_overlap");
        }

        @Test
        void missingPriceForALayoutCategoryReturns400() {
            Venue venue = createVenue("City" + unique());

            client.post().uri("/api/v1/shows")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(createMovie().id(), venue.screen().id(), localTime(2, 10),
                            Map.of(SeatCategory.SILVER, new BigDecimal("100.00"))))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:missing-prices")
                    .jsonPath("$.detail").value(detail -> assertThat((String) detail).contains("GOLD", "RECLINER"));
        }

        @Test
        void screenWithoutALayoutReturns400() {
            TheatreResponse theatre = createTheatre("City" + unique());
            ScreenResponse screen = createScreen(theatre.id());

            client.post().uri("/api/v1/shows")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(createMovie().id(), screen.id(), localTime(2, 10), ALL_PRICES))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:screen-without-layout");
        }

        @Test
        void pastStartTimeAndUnknownMovieAreRejected() {
            Venue venue = createVenue("City" + unique());

            client.post().uri("/api/v1/shows")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(createMovie().id(), venue.screen().id(), localTime(-1, 10), ALL_PRICES))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.errors.startTime").exists();

            client.post().uri("/api/v1/shows")
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ShowRequest(UUID.randomUUID(), venue.screen().id(), localTime(2, 10), ALL_PRICES))
                    .exchange()
                    .expectStatus().isNotFound();
        }

        @Test
        void showDetailsIncludeMovieVenueLayoutAndPrices() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            client.get().uri("/api/v1/shows/{id}", show.id())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.movie.title").isEqualTo(movie.title())
                    .jsonPath("$.theatre.city").isEqualTo(venue.theatre().city())
                    .jsonPath("$.screen.id").isEqualTo(venue.screen().id().toString())
                    .jsonPath("$.layout.seatCount").isEqualTo(12)
                    .jsonPath("$.layout.seats[0].seatId").isEqualTo("A1")
                    .jsonPath("$.prices.GOLD").isEqualTo(250.0);
        }

        @Test
        void movieShowtimesAreGroupedByTheatre() {
            String city = "City" + unique();
            Venue first = createVenue(city);
            Venue second = createVenue(city);
            Venue elsewhere = createVenue("Elsewhere" + unique());
            MovieResponse movie = createMovie();
            createShow(movie.id(), first.screen().id(), localTime(3, 10));
            createShow(movie.id(), first.screen().id(), localTime(3, 14));
            createShow(movie.id(), second.screen().id(), localTime(3, 18));
            createShow(movie.id(), elsewhere.screen().id(), localTime(3, 18));
            createShow(movie.id(), first.screen().id(), localTime(4, 10)); // another day
            LocalDate day = LocalDate.now(CINEMA_ZONE).plusDays(3);

            client.get().uri("/api/v1/movies/{id}/shows?city={c}&date={d}", movie.id(), city, day)
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.date").isEqualTo(day.toString())
                    .jsonPath("$.theatres.length()").isEqualTo(2)
                    .jsonPath("$.theatres[?(@.theatre.id == '%s')].shows.length()".formatted(first.theatre().id()))
                    .isEqualTo(List.of(2))
                    .jsonPath("$.theatres[?(@.theatre.id == '%s')].shows.length()".formatted(second.theatre().id()))
                    .isEqualTo(List.of(1));

            client.get().uri("/api/v1/movies/{id}/shows?date={d}", movie.id(), day)
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody().jsonPath("$.theatres.length()").isEqualTo(3);
        }

        @Test
        void deletingAScreenWithShowsReturns409() {
            Venue venue = createVenue("City" + unique());
            createShow(createMovie().id(), venue.screen().id(), localTime(2, 10));

            client.delete().uri("/api/v1/theatres/{t}/screens/{s}", venue.theatre().id(), venue.screen().id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isEqualTo(409);
        }

        @Test
        void deletingAShowFreesTheSlot() {
            Venue venue = createVenue("City" + unique());
            MovieResponse movie = createMovie();
            ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 10));

            client.delete().uri("/api/v1/shows/{id}", show.id())
                    .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                    .exchange()
                    .expectStatus().isNoContent();
            client.get().uri("/api/v1/shows/{id}", show.id()).exchange().expectStatus().isNotFound();
            createShow(movie.id(), venue.screen().id(), localTime(2, 10));
        }
    }
}
