package com.seatlock.catalog;

import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.SeatLayoutRequest;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.TheatreRequest;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.client.RestTestClient;

/**
 * Base class for integration tests: the full application on a random port, real infrastructure from
 * {@link TestcontainersConfiguration}, and a {@link RestTestClient} that sends real HTTP requests through the whole
 * stack, security filters included.
 *
 * <p>All subclasses share the same configuration, so Spring's test-context cache reuses one application context (and
 * one set of containers) across every IT class. Tests stay independent by creating their own data with unique names,
 * cities and screens, never by cleaning tables.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final ZoneId CINEMA_ZONE = ZoneId.of("Asia/Kolkata");
    protected static final Map<SeatCategory, BigDecimal> ALL_PRICES = Map.of(
            SeatCategory.SILVER, new BigDecimal("150.00"),
            SeatCategory.GOLD, new BigDecimal("250.00"),
            SeatCategory.RECLINER, new BigDecimal("400.00"));

    @LocalServerPort
    protected int port;

    @Autowired
    protected JwtService jwtService;

    protected RestTestClient client;

    @BeforeEach
    void setUpClient() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    // ---------------------------------------------------------------- tokens

    protected String adminToken() {
        return token(Role.ADMIN);
    }

    protected String userToken() {
        return token(Role.USER);
    }

    private String token(Role role) {
        return jwtService.createAccessToken(UUID.randomUUID(), role.name().toLowerCase() + "@example.com",
                "Test " + role, role);
    }

    protected static String bearer(String token) {
        return "Bearer " + token;
    }

    // ---------------------------------------------------------------- unique test data

    /** A short random suffix, so names and cities never collide across tests sharing one database. */
    protected static String unique() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** {@code days} from today at {@code hour}:00 in the cinemas' time zone. */
    protected static Instant localTime(int days, int hour) {
        return LocalDate.now(CINEMA_ZONE).plusDays(days).atTime(LocalTime.of(hour, 0)).atZone(CINEMA_ZONE)
                .toInstant().truncatedTo(ChronoUnit.SECONDS);
    }

    // ---------------------------------------------------------------- fixtures, created through the admin API

    protected static MovieRequest movieRequest(String title, String language, List<String> genres) {
        return new MovieRequest(title, "A test movie.", language, genres, 120, "UA", LocalDate.of(2026, 11, 1));
    }

    protected MovieResponse createMovie(MovieRequest request) {
        return client.post().uri("/api/v1/movies")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .exchange()
                .expectStatus().isCreated()
                .expectBody(MovieResponse.class).returnResult().getResponseBody();
    }

    protected MovieResponse createMovie() {
        return createMovie(movieRequest("Movie " + unique(), "English", List.of("Drama")));
    }

    protected TheatreResponse createTheatre(String city) {
        return client.post().uri("/api/v1/theatres")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Theatre " + unique(), city, "1 Test Street"))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(TheatreResponse.class).returnResult().getResponseBody();
    }

    protected ScreenResponse createScreen(UUID theatreId) {
        return client.post().uri("/api/v1/theatres/{id}/screens", theatreId)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ScreenRequest("Audi " + unique()))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(ScreenResponse.class).returnResult().getResponseBody();
    }

    /** 3 rows × 5 cols, aisle at col 3: row A SILVER, B GOLD, C RECLINER, 12 seats (A1..A4, B1..B4, C1..C4). */
    protected static SeatLayoutRequest smallLayout() {
        return new SeatLayoutRequest(3, 5, List.of(SeatCategory.SILVER, SeatCategory.GOLD, SeatCategory.RECLINER),
                Set.of(3), List.of());
    }

    protected void putLayout(UUID theatreId, UUID screenId, SeatLayoutRequest layout) {
        client.put().uri("/api/v1/theatres/{t}/screens/{s}/layout", theatreId, screenId)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(layout)
                .exchange()
                .expectStatus().isOk();
    }

    /** A new theatre in {@code city} with one screen that has {@link #smallLayout()}. */
    protected Venue createVenue(String city) {
        TheatreResponse theatre = createTheatre(city);
        ScreenResponse screen = createScreen(theatre.id());
        putLayout(theatre.id(), screen.id(), smallLayout());
        return new Venue(theatre, screen);
    }

    protected record Venue(TheatreResponse theatre, ScreenResponse screen) {
    }

    protected ShowResponse createShow(UUID movieId, UUID screenId, Instant start) {
        return client.post().uri("/api/v1/shows")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ShowRequest(movieId, screenId, start, ALL_PRICES))
                .exchange()
                .expectStatus().isCreated()
                .expectBody(ShowResponse.class).returnResult().getResponseBody();
    }
}
