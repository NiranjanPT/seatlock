package com.seatlock.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.temporaryRedirect;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static com.seatlock.gateway.support.BackendStubs.BOOKING;
import static com.seatlock.gateway.support.BackendStubs.CATALOG;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.seatlock.gateway.config.Routes;
import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestTokens;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.publisher.Flux;

/** Which backend each public path reaches, what is forwarded, and the gateway-wide body limit and security headers. */
class RoutingIT extends AbstractGatewayIT {

    @Autowired
    private RouteLocator routeLocator;

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            // auth
            "POST,   /api/v1/auth/login,                          auth",
            "POST,   /api/v1/auth/register,                       auth",
            "POST,   /api/v1/auth/refresh,                        auth",
            "GET,    /api/v1/users/me,                            auth",
            // catalog: reads, admin writes, poster, the shows catch-all
            "GET,    /api/v1/movies,                              catalog",
            "GET,    /api/v1/movies/m1,                           catalog",
            "POST,   /api/v1/movies,                              catalog",
            "GET,    /api/v1/theatres/t1/screens/s1/layout,       catalog",
            "GET,    /api/v1/shows/s1,                            catalog",
            "GET,    /api/v1/shows,                               catalog",
            "DELETE, /api/v1/shows/s1,                            catalog",
            "DELETE, /api/v1/movies/m1/poster,                    catalog",
            "GET,    /api/v1/admin/overview,                      catalog",
            "GET,    /api/v1/admin/shows,                         catalog",
            // booking: nested under shows (must win over catalog's /api/v1/shows/**), bookings, analytics
            "GET,    /api/v1/shows/s1/seats,                      booking",
            "POST,   /api/v1/shows/s1/holds,                      booking",
            "GET,    /api/v1/shows/s1/holds/me,                   booking",
            "GET,    /api/v1/shows/s1/holds/h1,                   booking",
            "DELETE, /api/v1/shows/s1/holds/h1,                   booking",
            "POST,   /api/v1/bookings,                            booking",
            "GET,    /api/v1/bookings/me,                         booking",
            "POST,   /api/v1/bookings/b1/cancel,                  booking",
            "GET,    /api/v1/analytics/revenue/daily,             booking",
    })
    void eachPathReachesItsService(String method, String path, String service) {
        client.method(HttpMethod.valueOf(method)).uri(path)
                .header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(TestTokens.admin(UUID.randomUUID())))
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.service").isEqualTo(service);

        assertThat(BackendStubs.requests(service)).singleElement()
                .satisfies(request -> assertThat(request.getUrl()).isEqualTo(path));
        assertThat(BackendStubs.totalRequests()).as("no other backend was called").isEqualTo(1);
    }

    @Test
    void bookingRoutesUnderShowsAreOrderedBeforeCatalog() {
        Map<String, Integer> orders = routeLocator.getRoutes().collectList().block().stream()
                .collect(Collectors.toMap(Route::getId, Route::getOrder));

        assertThat(orders.get(Routes.BOOKING_SHOW_SEATS)).isLessThan(orders.get(Routes.CATALOG));
        assertThat(orders.get(Routes.BOOKING_SHOW_HOLDS)).isLessThan(orders.get(Routes.CATALOG));
        assertThat(orders.keySet()).as("nothing routes /internal").noneMatch(id -> id.contains("internal"));
    }

    @Test
    void forwardsMethodPathQueryBodyAndClientHeadersUnchanged() {
        String token = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));
        String body = "{\"holdId\":\"h1\",\"paymentOutcome\":\"SUCCESS\"}";

        client.post().uri("/api/v1/bookings?trace=yes&x=1")
                .header(HttpHeaders.AUTHORIZATION, token)
                .header("Idempotency-Key", "6f1c4f3e-checkout-1")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(BOOKING).getFirst();
        assertThat(received.getUrl()).isEqualTo("/api/v1/bookings?trace=yes&x=1");
        assertThat(received.getBodyAsString()).isEqualTo(body);
        assertThat(received.getHeader(HttpHeaders.AUTHORIZATION)).as("token forwarded as is").isEqualTo(token);
        assertThat(received.getHeader("Idempotency-Key")).isEqualTo("6f1c4f3e-checkout-1");
        assertThat(received.getHeader(HttpHeaders.CONTENT_TYPE)).startsWith("application/json");
    }

    @Test
    void posterRedirectIsPassedThroughToTheBrowser() {
        BackendStubs.server(CATALOG).stubFor(get(urlEqualTo("/api/v1/movies/m1/poster"))
                .willReturn(temporaryRedirect("http://localhost:9002/posters/m1.jpg?X-Amz-Signature=abc")));

        client.get().uri("/api/v1/movies/m1/poster")
                .exchange()
                .expectStatus().isFound()
                .expectHeader().valueEquals(HttpHeaders.LOCATION, "http://localhost:9002/posters/m1.jpg?X-Amz-Signature=abc");
    }

    @Test
    void unknownPathIs404ProblemDetail() {
        client.get().uri("/api/v2/movies")
                .exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:not-found")
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.instance").isEqualTo("/api/v2/movies")
                .jsonPath("$.correlationId").isNotEmpty();
        assertThat(BackendStubs.totalRequests()).isZero();
    }

    @Test
    void bodyOverOneMegabyteIs413WithoutReachingTheBackend() {
        byte[] tooBig = new byte[1024 * 1024 + 1];

        client.post().uri("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(tooBig)
                .exchange()
                .expectStatus().isEqualTo(413)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:payload-too-large")
                .jsonPath("$.correlationId").isNotEmpty();
        assertThat(BackendStubs.totalRequests()).isZero();
    }

    @Test
    void chunkedBodyOverOneMegabyteIsCutOffWith413() {
        // 20 x 64 KiB = 1.25 MiB, streamed without Content-Length (Transfer-Encoding: chunked)
        Flux<DataBuffer> chunks = Flux.range(0, 20)
                .map(i -> DefaultDataBufferFactory.sharedInstance.wrap(new byte[64 * 1024]));

        client.post().uri("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(BodyInserters.fromDataBuffers(chunks))
                .exchange()
                .expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:payload-too-large");
        assertThat(BackendStubs.requests(AUTH)).as("no complete request reached auth").isEmpty();
    }

    @Test
    void smallChunkedBodyIsForwarded() {
        Flux<DataBuffer> chunks = Flux.just("{\"email\":", "\"a@b.c\"}")
                .map(s -> DefaultDataBufferFactory.sharedInstance.wrap(s.getBytes()));

        client.post().uri("/api/v1/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .body(BodyInserters.fromDataBuffers(chunks))
                .exchange()
                .expectStatus().isOk();
        assertThat(BackendStubs.requests(AUTH).getFirst().getBodyAsString()).isEqualTo("{\"email\":\"a@b.c\"}");
    }

    @Test
    void routedResponsesCarrySecurityHeadersButNoHstsWithoutTls() {
        client.get().uri("/api/v1/movies")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().valueEquals("X-Frame-Options", "DENY")
                .expectHeader().valueEquals("Referrer-Policy", "no-referrer")
                .expectHeader().valueEquals("X-XSS-Protection", "0")
                .expectHeader().doesNotExist("Strict-Transport-Security");
    }

}
