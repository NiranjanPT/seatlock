package com.seatlock.booking;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for catalog-service in integration tests: a real HTTP server (WireMock) answering
 * {@code GET /internal/v1/shows/{id}} with a {@link ShowSeatingInfo}, serialised by the application's own
 * {@link JsonMapper}, so the JSON is exactly what catalog sends.
 *
 * <p>Every show gets a new random id, so tests never share seats.
 */
public class CatalogStub {

    public static final BigDecimal SILVER_PRICE = new BigDecimal("150.00");
    public static final BigDecimal GOLD_PRICE = new BigDecimal("250.00");
    public static final String MOVIE_TITLE = "Orbit";
    public static final String THEATRE_NAME = "Garden City Cinemas";
    public static final String CITY = "Bengaluru";
    public static final String SCREEN_NAME = "Screen 1";

    private final WireMockServer server;
    private final JsonMapper jsonMapper;

    CatalogStub(WireMockServer server, JsonMapper jsonMapper) {
        this.server = server;
        this.jsonMapper = jsonMapper;
    }

    /** A show starting in two days: row A SILVER (A1–A5), row B GOLD (B1–B5). */
    public ShowSeatingInfo newShow() {
        return newShow(Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS));
    }

    public ShowSeatingInfo newShow(Instant startTime) {
        List<SeatInfo> seats = new ArrayList<>();
        for (int n = 1; n <= 5; n++) {
            seats.add(new SeatInfo("A" + n, "A", n, 1, n, SeatCategory.SILVER));
        }
        for (int n = 1; n <= 5; n++) {
            seats.add(new SeatInfo("B" + n, "B", n, 2, n, SeatCategory.GOLD));
        }
        ShowSeatingInfo show = new ShowSeatingInfo(UUID.randomUUID(), UUID.randomUUID(), MOVIE_TITLE,
                UUID.randomUUID(), THEATRE_NAME, CITY, UUID.randomUUID(), SCREEN_NAME, startTime, startTime.plus(2, ChronoUnit.HOURS), seats,
                Map.of(SeatCategory.SILVER, SILVER_PRICE, SeatCategory.GOLD, GOLD_PRICE));
        server.stubFor(get(path(show.showId())).willReturn(okJson(jsonMapper.writeValueAsString(show))));
        return show;
    }

    /** The admin moved the show in catalog: from now on catalog answers with the new start (and end) time. */
    public ShowSeatingInfo reschedule(ShowSeatingInfo show, Instant newStart) {
        ShowSeatingInfo moved = new ShowSeatingInfo(show.showId(), show.movieId(), show.movieTitle(), show.theatreId(),
                show.theatreName(), show.city(), show.screenId(), show.screenName(), newStart,
                newStart.plus(Duration.between(show.startTime(), show.endTime())), show.seats(),
                show.prices());
        server.stubFor(get(path(show.showId())).willReturn(okJson(jsonMapper.writeValueAsString(moved))));
        return moved;
    }

    /** catalog answers 404 for this show. */
    public UUID missingShow() {
        UUID showId = UUID.randomUUID();
        server.stubFor(get(path(showId)).willReturn(aResponse().withStatus(404)));
        return showId;
    }

    /** catalog answers, but only after {@code delayMillis}. */
    public UUID slowShow(int delayMillis) {
        UUID showId = UUID.randomUUID();
        server.stubFor(get(path(showId)).willReturn(okJson("{}").withFixedDelay(delayMillis)));
        return showId;
    }

    /** catalog fails with a 500. */
    public UUID brokenShow() {
        UUID showId = UUID.randomUUID();
        server.stubFor(get(path(showId)).willReturn(aResponse().withStatus(500)));
        return showId;
    }

    /** The requests booking-service made for this show. */
    public List<LoggedRequest> requestsFor(UUID showId) {
        return server.findAll(getRequestedFor(path(showId)));
    }

    private static com.github.tomakehurst.wiremock.matching.UrlPathPattern path(UUID showId) {
        return urlPathEqualTo("/internal/v1/shows/" + showId);
    }
}
