package com.seatlock.gateway;

import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static com.seatlock.gateway.support.BackendStubs.BOOKING;
import static com.seatlock.gateway.support.BackendStubs.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestTokens;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

/** JWT validation at the edge, public routes, and the trusted X-User-* headers. */
class AuthenticationIT extends AbstractGatewayIT {

    static Stream<Arguments> badCredentials() {
        return Stream.of(
                Arguments.of("no Authorization header", (Supplier<String>) () -> null),
                Arguments.of("not a bearer token", (Supplier<String>) () -> "Basic dXNlcjpwYXNz"),
                Arguments.of("malformed token", (Supplier<String>) () -> "Bearer not.a.jwt"),
                Arguments.of("forged signature", (Supplier<String>) () -> TestTokens.bearer(TestTokens.forged())),
                Arguments.of("expired", (Supplier<String>) () -> TestTokens.bearer(TestTokens.expired())),
                Arguments.of("wrong issuer", (Supplier<String>) () -> TestTokens.bearer(TestTokens.wrongIssuer())));
    }

    static Stream<Arguments> protectedRoutesWithBadCredentials() {
        String[][] routes = {
                {"GET", "/api/v1/users/me"},
                {"GET", "/api/v1/bookings/me"},
                {"POST", "/api/v1/bookings"},
                {"GET", "/api/v1/analytics/occupancy"},
                {"GET", "/api/v1/shows/s1/seats"},
                {"POST", "/api/v1/shows/s1/holds"},
                {"POST", "/api/v1/movies"},
                {"DELETE", "/api/v1/shows/s1"},
                // Admin reads: unlike catalog's public GETs, they need a token at the gateway too
                {"GET", "/api/v1/admin/overview"},
                {"GET", "/api/v1/admin/shows"},
        };
        return Stream.of(routes).flatMap(route -> badCredentials()
                .map(credential -> Arguments.of(route[0], route[1], credential.get()[0], credential.get()[1])));
    }

    @ParameterizedTest(name = "{0} {1} with {2} → 401")
    @MethodSource("protectedRoutesWithBadCredentials")
    void protectedRouteWithoutAValidTokenIs401(String method, String path, String why,
                                               Supplier<String> authorization) {
        String header = authorization.get();
        client.method(HttpMethod.valueOf(method)).uri(path)
                .headers(h -> {
                    if (header != null) {
                        h.set(HttpHeaders.AUTHORIZATION, header);
                    }
                })
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE,
                        header == null ? "Bearer" : "Bearer error=\"invalid_token\"")
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized")
                .jsonPath("$.status").isEqualTo(401)
                .jsonPath("$.instance").isEqualTo(path)
                .jsonPath("$.correlationId").isNotEmpty();

        assertThat(BackendStubs.totalRequests()).as("the backend is never called").isZero();
    }

    @ParameterizedTest(name = "{0} {1} needs no token")
    @CsvSource({
            "GET,  /api/v1/movies,              catalog",
            "GET,  /api/v1/movies/m1/poster,    catalog",
            "HEAD, /api/v1/movies/m1,           catalog",
            "GET,  /api/v1/theatres,            catalog",
            "GET,  /api/v1/shows/s1,            catalog",
            "POST, /api/v1/auth/register,       auth",
            "POST, /api/v1/auth/login,          auth",
            "POST, /api/v1/auth/refresh,        auth",
            "POST, /api/v1/auth/logout,         auth",
    })
    void publicRoutesWorkWithoutAToken(String method, String path, String service) {
        client.method(HttpMethod.valueOf(method)).uri(path)
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(service).getFirst();
        assertThat(received.containsHeader(HttpHeaders.AUTHORIZATION)).isFalse();
        assertThat(received.containsHeader("X-User-Id")).isFalse();
    }

    @Test
    void healthNeedsNoToken() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    @Test
    void validTokenAddsTrustedUserHeadersAndIsForwardedUnchanged() {
        UUID userId = UUID.randomUUID();
        String authorization = TestTokens.bearer(TestTokens.admin(userId));

        client.get().uri("/api/v1/bookings/me")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(BOOKING).getFirst();
        assertThat(received.getHeader("X-User-Id")).isEqualTo(userId.toString());
        assertThat(received.getHeader("X-User-Roles")).isEqualTo("ADMIN");
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(authorization);
    }

    @Test
    void spoofedUserHeadersAreStrippedAndReplacedFromTheToken() {
        UUID userId = UUID.randomUUID();

        client.post().uri("/api/v1/shows/s1/holds")
                .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(TestTokens.user(userId)))
                .header("X-User-Id", "00000000-0000-0000-0000-000000000001")
                .header("x-user-roles", "ADMIN")
                .header("X-USER-EMAIL", "admin@seatlock.local")
                .header("X-User-Anything", "spoofed")
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(BOOKING).getFirst();
        assertThat(received.getHeaders().getHeader("X-User-Id").values()).containsExactly(userId.toString());
        assertThat(received.getHeaders().getHeader("X-User-Roles").values()).containsExactly("USER");
        assertThat(received.containsHeader("X-User-Email")).isFalse();
        assertThat(received.containsHeader("X-User-Anything")).isFalse();
    }

    @Test
    void spoofedUserHeadersAreStrippedOnAnonymousPublicRequests() {
        client.get().uri("/api/v1/movies")
                .header("X-User-Id", "00000000-0000-0000-0000-000000000001")
                .header("X-User-Roles", "ADMIN")
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(CATALOG).getFirst();
        assertThat(received.containsHeader("X-User-Id")).isFalse();
        assertThat(received.containsHeader("X-User-Roles")).isFalse();
    }

    @Test
    void invalidTokenOnAPublicRouteContinuesAsAnonymousAndTheServiceDecides() {
        String expired = TestTokens.bearer(TestTokens.expired());

        client.get().uri("/api/v1/movies")
                .header(HttpHeaders.AUTHORIZATION, expired)
                .header("X-User-Id", "spoofed")
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(CATALOG).getFirst();
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo(expired);
        assertThat(received.containsHeader("X-User-Id")).isFalse();
    }

    @Test
    void catalogWritesNeedATokenWhileReadsDoNot() {
        client.post().uri("/api/v1/movies").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();
        assertThat(BackendStubs.requests(CATALOG)).hasSize(1);
        assertThat(BackendStubs.requests(AUTH)).isEmpty();
    }
}
