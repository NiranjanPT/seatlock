package com.seatlock.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * Browser ("web") mode of auth-service: the refresh token is an HttpOnly cookie on {@code /api/v1/auth}. The gateway
 * must pass the request's {@code Cookie} and {@code X-Auth-Client} headers to auth, and auth's {@code Set-Cookie}
 * back to the browser, untouched. The SPA is served from the same origin as the API (Vite proxy locally, nginx in
 * containers), so these requests are never CORS requests.
 */
class AuthCookieIT extends AbstractGatewayIT {

    private static final String SET_COOKIE =
            "seatlock_refresh=new-token; Path=/api/v1/auth; Max-Age=604800; HttpOnly; SameSite=Strict";
    private static final String CLEAR_COOKIE =
            "seatlock_refresh=; Path=/api/v1/auth; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; HttpOnly; "
                    + "SameSite=Strict";

    @Test
    void refreshCookieAndModeHeaderReachAuthAndTheNewCookieReachesTheBrowser() {
        BackendStubs.server(AUTH).stubFor(post(urlEqualTo("/api/v1/auth/refresh"))
                .willReturn(okJson("{\"accessToken\":\"a\"}").withHeader(HttpHeaders.SET_COOKIE, SET_COOKIE)));

        client.post().uri("/api/v1/auth/refresh")
                .header("X-Auth-Client", "web")
                .cookie("seatlock_refresh", "old-token")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.SET_COOKIE, SET_COOKIE);

        LoggedRequest received = BackendStubs.requests(AUTH).getFirst();
        assertThat(received.getHeader(HttpHeaders.COOKIE)).isEqualTo("seatlock_refresh=old-token");
        assertThat(received.getHeader("X-Auth-Client")).isEqualTo("web");
    }

    @Test
    void logoutCookieDeletionReachesTheBrowserUnchanged() {
        BackendStubs.server(AUTH).stubFor(post(urlEqualTo("/api/v1/auth/logout"))
                .willReturn(okJson("{}").withStatus(204).withHeader(HttpHeaders.SET_COOKIE, CLEAR_COOKIE)));

        client.post().uri("/api/v1/auth/logout")
                .header("X-Auth-Client", "web")
                .cookie("seatlock_refresh", "token")
                .exchange()
                .expectStatus().isNoContent()
                .expectHeader().valueEquals(HttpHeaders.SET_COOKIE, CLEAR_COOKIE);
    }

    @Test
    void withoutTheModeHeaderNothingIsAdded() {
        client.post().uri("/api/v1/auth/refresh")
                .header(HttpHeaders.CONTENT_TYPE, "application/json")
                .bodyValue("{\"refreshToken\":\"t\"}")
                .exchange()
                .expectStatus().isOk();

        LoggedRequest received = BackendStubs.requests(AUTH).getFirst();
        assertThat(received.containsHeader("X-Auth-Client")).isFalse();
        assertThat(received.containsHeader(HttpHeaders.COOKIE)).isFalse();
    }

    @Test
    void sameOriginRequestFromTheSpaIsNotACorsRequest() {
        // Behind the Vite proxy / nginx the browser's Origin equals the Host the gateway sees: not CORS, so the mode
        // header needs no CORS allowance and the request reaches auth.
        client.post().uri("/api/v1/auth/refresh")
                .header(HttpHeaders.ORIGIN, baseUrl())
                .header("X-Auth-Client", "web")
                .cookie("seatlock_refresh", "token")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);

        assertThat(BackendStubs.requests(AUTH)).hasSize(1);
    }
}
