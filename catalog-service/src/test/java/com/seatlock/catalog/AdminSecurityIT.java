package com.seatlock.catalog;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.TheatreRequest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Who may call what. Browsing is public; writes need ROLE_ADMIN; the internal endpoint needs any valid token. The
 * service verifies the JWT itself and never trusts identity headers set by a caller (defence in depth, decision 6).
 */
class AdminSecurityIT extends AbstractIntegrationTest {

    @Test
    void browsingNeedsNoToken() {
        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();
        client.get().uri("/api/v1/theatres").exchange().expectStatus().isOk();
        MovieResponse movie = createMovie();
        client.get().uri("/api/v1/movies/{id}", movie.id()).exchange().expectStatus().isOk();
        client.get().uri("/api/v1/movies/{id}/shows", movie.id()).exchange().expectStatus().isOk();
    }

    @Test
    void writeWithoutATokenReturns401Problem() {
        client.post().uri("/api/v1/movies")
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Nope", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized");
    }

    @Test
    void userRoleGets403OnEveryAdminEndpoint() {
        String user = bearer(userToken());

        client.post().uri("/api/v1/movies")
                .header(HttpHeaders.AUTHORIZATION, user)
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Nope", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:forbidden")
                .jsonPath("$.status").isEqualTo(403);

        client.post().uri("/api/v1/theatres")
                .header(HttpHeaders.AUTHORIZATION, user)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Nope", "Pune", "Nowhere"))
                .exchange()
                .expectStatus().isForbidden();

        Venue venue = createVenue("City" + unique());
        client.put().uri("/api/v1/theatres/{t}/screens/{s}/layout", venue.theatre().id(), venue.screen().id())
                .header(HttpHeaders.AUTHORIZATION, user)
                .contentType(MediaType.APPLICATION_JSON)
                .body(smallLayout())
                .exchange()
                .expectStatus().isForbidden();

        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(2, 18));
        client.delete().uri("/api/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, user)
                .exchange()
                .expectStatus().isForbidden();
        client.delete().uri("/api/v1/movies/{id}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, user)
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void adminRoleMayWrite() {
        client.post().uri("/api/v1/theatres")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Admin Theatre " + unique(), "Pune", "1 Main Road"))
                .exchange()
                .expectStatus().isCreated()
                .expectHeader().exists(HttpHeaders.LOCATION);
    }

    @Test
    void identityHeadersAloneAreNotTrusted() {
        client.post().uri("/api/v1/movies")
                .header("X-User-Id", "00000000-0000-0000-0000-000000000001")
                .header("X-User-Roles", "ADMIN")
                .header("X-User-Role", "ADMIN")
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Nope", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = adminToken();
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("A") ? "BB" : "AA");

        client.post().uri("/api/v1/movies")
                .header(HttpHeaders.AUTHORIZATION, bearer(tampered))
                .contentType(MediaType.APPLICATION_JSON)
                .body(movieRequest("Nope", "English", List.of("Drama")))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void internalEndpointNeedsATokenButNoParticularRole() {
        Venue venue = createVenue("City" + unique());
        ShowResponse show = createShow(createMovie().id(), venue.screen().id(), localTime(2, 10));

        client.get().uri("/internal/v1/shows/{id}", show.id())
                .exchange()
                .expectStatus().isUnauthorized();
        client.get().uri("/internal/v1/shows/{id}", show.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .exchange()
                .expectStatus().isOk();
    }
}
