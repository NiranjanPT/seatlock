package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.api.dto.DailyRevenue;
import com.seatlock.booking.api.dto.MovieRevenue;
import com.seatlock.booking.api.dto.ShowOccupancy;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;

/** Admin analytics: only admins; only confirmed bookings count as revenue; occupancy from the seat states. */
class AnalyticsIT extends AbstractIntegrationTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");

    private <T> T adminGet(String uri, ParameterizedTypeReference<T> type) {
        return client.get().uri(uri)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isOk()
                .expectBody(type).returnResult().getResponseBody();
    }

    /** One show: two confirmed bookings (3 seats, 550.00), one cancelled, one failed, one seat held. */
    private ShowSeatingInfo showWithMixedBookings() {
        ShowSeatingInfo show = catalog.newShow();
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID carol = UUID.randomUUID();
        UUID dave = UUID.randomUUID();
        checkout(alice, hold(alice, show.showId(), "A1", "A2").holdId());
        checkout(bob, hold(bob, show.showId(), "B1").holdId());
        BookingResponse cancelled = checkout(carol, hold(carol, show.showId(), "B2").holdId());
        client.post().uri("/api/v1/bookings/{id}/cancel", cancelled.bookingId())
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(carol)))
                .exchange().expectStatus().isOk();
        postCheckout(dave, UUID.randomUUID().toString(), hold(dave, show.showId(), "B3").holdId(),
                PaymentSimulation.FAILURE).expectStatus().isEqualTo(402);
        hold(UUID.randomUUID(), show.showId(), "A5");
        return show;
    }

    @Test
    void analyticsAreForAdminsOnly() {
        for (String uri : List.of("/api/v1/analytics/revenue/daily", "/api/v1/analytics/revenue/movies",
                "/api/v1/analytics/occupancy")) {
            client.get().uri(uri)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(UUID.randomUUID())))
                    .exchange().expectStatus().isForbidden();
            client.get().uri(uri).exchange().expectStatus().isUnauthorized();
        }
    }

    @Test
    void revenuePerMovieCountsConfirmedBookingsOnly() {
        ShowSeatingInfo show = showWithMixedBookings();

        List<MovieRevenue> movies = adminGet("/api/v1/analytics/revenue/movies",
                new ParameterizedTypeReference<>() { });

        MovieRevenue movie = movies.stream().filter(m -> m.movieId().equals(show.movieId())).findFirst()
                .orElseThrow();
        assertThat(movie.movieTitle()).isEqualTo(CatalogStub.MOVIE_TITLE);
        assertThat(movie.bookings()).isEqualTo(2);
        assertThat(movie.seats()).isEqualTo(3);
        assertThat(movie.revenue()).isEqualByComparingTo(new BigDecimal("550.00"));
    }

    @Test
    void revenuePerDayListsEveryDayOfThePeriod() {
        showWithMixedBookings();
        LocalDate today = LocalDate.now(ZONE);

        List<DailyRevenue> days = adminGet("/api/v1/analytics/revenue/daily?from=" + today.minusDays(2) + "&to="
                + today, new ParameterizedTypeReference<>() { });

        assertThat(days).extracting(DailyRevenue::date)
                .containsExactly(today.minusDays(2), today.minusDays(1), today);
        assertThat(days.get(0).bookings()).isZero();
        assertThat(days.get(0).revenue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(days.get(2).bookings()).isGreaterThanOrEqualTo(2);
        assertThat(days.get(2).revenue()).isGreaterThanOrEqualTo(new BigDecimal("550.00"));
    }

    @Test
    void occupancyComesFromTheSeatStates() {
        ShowSeatingInfo show = showWithMixedBookings();

        List<ShowOccupancy> shows = adminGet("/api/v1/analytics/occupancy?showId=" + show.showId(),
                new ParameterizedTypeReference<>() { });

        assertThat(shows).singleElement().satisfies(occupancy -> {
            assertThat(occupancy.totalSeats()).isEqualTo(10);
            assertThat(occupancy.bookedSeats()).isEqualTo(3);
            assertThat(occupancy.heldSeats()).isEqualTo(1);
            assertThat(occupancy.occupancyPercent()).isEqualByComparingTo("30.0");
            assertThat(occupancy.movieTitle()).isEqualTo(CatalogStub.MOVIE_TITLE);
            assertThat(occupancy.showStartTime()).isEqualTo(show.startTime());
        });
        List<ShowOccupancy> recent = adminGet("/api/v1/analytics/occupancy?limit=200",
                new ParameterizedTypeReference<>() { });
        assertThat(recent).extracting(ShowOccupancy::showId).contains(show.showId());
    }

    @Test
    void invalidPeriodsAreRejected() {
        LocalDate today = LocalDate.now(ZONE);
        client.get().uri("/api/v1/analytics/revenue/daily?from=" + today + "&to=" + today.minusDays(1))
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed");
        client.get().uri("/api/v1/analytics/revenue/movies?from=" + today.minusDays(400) + "&to=" + today)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isBadRequest();
        client.get().uri("/api/v1/analytics/occupancy?limit=0")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isBadRequest();
    }
}
