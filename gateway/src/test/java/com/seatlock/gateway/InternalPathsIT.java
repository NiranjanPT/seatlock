package com.seatlock.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestTokens;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code /internal/**} is never routed, even though catalog really serves {@code /internal/v1/shows/{id}} and the
 * stubs here answer it, and path tricks that a backend might normalise into an internal path are refused.
 *
 * <p>Uses the JDK HttpClient, which sends the path bytes exactly as given (no normalisation of {@code ..}).
 */
class InternalPathsIT extends AbstractGatewayIT {

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void everyBackendExposesAnInternalApi() {
        for (String service : new String[] {BackendStubs.AUTH, BackendStubs.CATALOG, BackendStubs.BOOKING}) {
            BackendStubs.server(service).stubFor(get(urlPathMatching("(?i).*internal.*"))
                    .willReturn(okJson("{\"secret\":\"internal data\"}")));
        }
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "/internal/v1/shows/s1,                                  404",
            "/internal,                                              404",
            "/INTERNAL/v1/shows/s1,                                  404",
            "/Internal/v1/shows/s1,                                  404",
            "/%69nternal/v1/shows/s1,                                404",
            // traversal from a public route's prefix
            "/api/v1/shows/../../../internal/v1/shows/s1,            400",
            "/api/v1/shows/..%2f..%2f..%2finternal/v1/shows/s1,      400",
            "/api/v1/shows/%2e%2e/%2e%2e/%2e%2e/internal/v1/shows/s1, 400",
            "/api/v1/shows/s1/./seats,                               400",
            "/api/v1/shows;x=1/s1,                                   400",
            "//internal/v1/shows/s1,                                 400",
            "/api/v1/shows/..%5c..%5cinternal,                       400",
    })
    void neverReachesABackend(String path, int expectedStatus) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .header("Authorization", TestTokens.bearer(TestTokens.admin(UUID.randomUUID())))
                .GET().build();

        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(expectedStatus);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(response.body()).doesNotContain("internal data");
        assertThat(BackendStubs.totalRequests()).as("no backend saw the request").isZero();
        for (String service : new String[] {BackendStubs.AUTH, BackendStubs.CATALOG, BackendStubs.BOOKING}) {
            assertThat(BackendStubs.server(service).findAll(
                    com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor(anyUrl()))).isEmpty();
        }
    }
}
