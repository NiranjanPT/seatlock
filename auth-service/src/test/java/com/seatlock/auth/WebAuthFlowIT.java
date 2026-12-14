package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.api.RefreshCookies;
import com.seatlock.auth.api.dto.LoginRequest;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.EntityExchangeResult;

/**
 * Web mode ({@code X-Auth-Client: web}): the refresh token travels only in an HttpOnly cookie. API mode (no header)
 * is covered by {@link AuthFlowIT} and must not change.
 */
class WebAuthFlowIT extends AbstractIntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON = new ParameterizedTypeReference<>() {
    };

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void loginSetsAnHttpOnlyCookieAndLeavesTheRefreshTokenOutOfTheBody() {
        String email = uniqueEmail();
        register("Web User", email, PASSWORD);

        EntityExchangeResult<Map<String, Object>> result = client.post().uri("/api/v1/auth/login")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, PASSWORD))
                .exchange()
                .expectStatus().isOk()
                .expectBody(JSON)
                .returnResult();

        assertThat(result.getResponseBody())
                .containsKeys("accessToken", "tokenType", "expiresIn", "refreshExpiresIn")
                .doesNotContainKey("refreshToken");
        String setCookie = setCookie(result);
        assertThat(setCookie).startsWith(RefreshCookies.NAME + "=");
        assertThat(attributes(setCookie)).contains(
                "HttpOnly", "SameSite=Strict", "Path=/api/v1/auth", "Max-Age=604800");
        assertThat(attributes(setCookie)).doesNotContain("Secure");
        assertThat(cookieValue(setCookie)).hasSize(43); // the opaque token, base64url of 32 bytes
    }

    @Test
    void refreshReadsTheCookieAndRotatesIt() {
        WebSession first = webLogin();

        WebSession second = webRefresh(first.cookie());

        assertThat(second.cookie()).isNotEqualTo(first.cookie());
        assertThat(second.accessToken()).isNotEqualTo(first.accessToken());
        client.get().uri("/api/v1/users/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + second.accessToken())
                .exchange()
                .expectStatus().isOk();
    }

    @Test
    void refreshWithoutACookieIs401() {
        client.post().uri("/api/v1/auth/refresh")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-refresh-token");
    }

    @Test
    void reusingARotatedCookieAfterTheGraceRevokesTheFamilyAndLeavesTheCookieAlone() {
        WebSession first = webLogin();
        WebSession second = webRefresh(first.cookie());
        // Replayed later than the 10 s reuse grace
        assertThat(jdbc.update("""
                update refresh_tokens set revoked_at = revoked_at - interval '11 seconds'
                where token_hash = encode(sha256(?::bytea), 'hex')""", first.cookie())).isEqualTo(1);

        // An old cookie value comes back: reuse detection works in web mode too
        client.post().uri("/api/v1/auth/refresh")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .cookie(RefreshCookies.NAME, first.cookie())
                .exchange()
                .expectStatus().isUnauthorized()
                // A failed refresh must not delete the (possibly newer) cookie
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE);

        assertThat(revokedReasons(first.cookie())).contains("REUSE").doesNotContainNull();
        expectWebRefreshRejected(second.cookie());
    }

    /**
     * P16 F-J1, as the browser saw it on AWS: the page reloads while its refresh is in flight, so the reloaded page
     * sends the old cookie again. Inside the grace it gets a new cookie in the same session; a further replay is reuse.
     */
    @Test
    void aReloadWithTheOldCookieInsideTheGraceKeepsTheSessionOnce() {
        WebSession first = webLogin();
        WebSession second = webRefresh(first.cookie());

        WebSession reloaded = webRefresh(first.cookie()); // 200 with a new cookie and no token in the body (toSession)

        assertThat(reloaded.cookie()).isNotIn(first.cookie(), second.cookie());
        assertThat(familyOf(reloaded.cookie())).isEqualTo(familyOf(first.cookie()));
        client.get().uri("/api/v1/users/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + reloaded.accessToken())
                .exchange()
                .expectStatus().isOk();
        WebSession next = webRefresh(reloaded.cookie()); // the reloaded tab keeps refreshing normally

        // The old cookie a third time: reuse, the family is revoked and no cookie is touched
        client.post().uri("/api/v1/auth/refresh")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .cookie(RefreshCookies.NAME, first.cookie())
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE);
        assertThat(revokedReasons(first.cookie())).contains("REUSE").doesNotContainNull();
        expectWebRefreshRejected(next.cookie());
        expectWebRefreshRejected(second.cookie());
    }

    @Test
    void logoutRevokesTheSessionAndDeletesTheCookie() {
        WebSession session = webLogin();

        EntityExchangeResult<Void> result = client.post().uri("/api/v1/auth/logout")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .cookie(RefreshCookies.NAME, session.cookie())
                .exchange()
                .expectStatus().isNoContent()
                .expectBody().isEmpty();

        String setCookie = setCookie(result);
        assertThat(cookieValue(setCookie)).isEmpty();
        assertThat(attributes(setCookie)).contains("Max-Age=0", "Path=/api/v1/auth", "HttpOnly", "SameSite=Strict");
        expectWebRefreshRejected(session.cookie());
        // Logged out, not "reused": the stale refresh raised no alarm
        assertThat(revokedReasons(session.cookie())).containsExactly("LOGOUT");
    }

    @Test
    void logoutWithoutACookieStill204AndDeletesTheCookie() {
        EntityExchangeResult<Void> result = client.post().uri("/api/v1/auth/logout")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .exchange()
                .expectStatus().isNoContent()
                .expectBody().isEmpty();

        assertThat(attributes(setCookie(result))).contains("Max-Age=0");
    }

    @Test
    void withoutTheHeaderTheCookieIsIgnored() {
        WebSession session = webLogin();

        // API mode: the refresh token must be in the body; a cookie alone does not count (CSRF defence)
        client.post().uri("/api/v1/auth/refresh")
                .cookie(RefreshCookies.NAME, session.cookie())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors.refreshToken").exists();
        client.post().uri("/api/v1/auth/logout")
                .cookie(RefreshCookies.NAME, session.cookie())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .exchange()
                .expectStatus().isBadRequest();

        // Neither request touched the session
        webRefresh(session.cookie());
    }

    @Test
    void apiModeLoginIsUnchanged() {
        String email = uniqueEmail();
        register("Api User", email, PASSWORD);

        client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, PASSWORD))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
                .expectBody().jsonPath("$.refreshToken").isNotEmpty();
    }

    @Test
    void anotherHeaderValueMeansApiMode() {
        String email = uniqueEmail();
        register("Other Client", email, PASSWORD);

        client.post().uri("/api/v1/auth/login")
                .header(RefreshCookies.CLIENT_HEADER, "mobile")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, PASSWORD))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
                .expectBody().jsonPath("$.refreshToken").isNotEmpty();
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** What a browser tab holds after login/refresh: the access token (memory) and the cookie (cookie jar). */
    private record WebSession(String accessToken, String cookie) {
    }

    private WebSession webLogin() {
        String email = uniqueEmail();
        register("Web User", email, PASSWORD);
        return toSession(client.post().uri("/api/v1/auth/login")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, PASSWORD))
                .exchange()
                .expectStatus().isOk()
                .expectBody(JSON)
                .returnResult());
    }

    private WebSession webRefresh(String cookie) {
        return toSession(client.post().uri("/api/v1/auth/refresh")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .cookie(RefreshCookies.NAME, cookie)
                .exchange()
                .expectStatus().isOk()
                .expectBody(JSON)
                .returnResult());
    }

    private void expectWebRefreshRejected(String cookie) {
        client.post().uri("/api/v1/auth/refresh")
                .header(RefreshCookies.CLIENT_HEADER, "web")
                .cookie(RefreshCookies.NAME, cookie)
                .exchange()
                .expectStatus().isUnauthorized();
    }

    private static WebSession toSession(EntityExchangeResult<Map<String, Object>> result) {
        Map<String, Object> body = result.getResponseBody();
        assertThat(body).doesNotContainKey("refreshToken");
        return new WebSession((String) body.get("accessToken"), cookieValue(setCookie(result)));
    }

    private static String setCookie(EntityExchangeResult<?> result) {
        List<String> values = result.getResponseHeaders().get(HttpHeaders.SET_COOKIE);
        assertThat(values).as("exactly one Set-Cookie").hasSize(1);
        return values.getFirst();
    }

    private static String cookieValue(String setCookie) {
        String nameValue = setCookie.split(";", 2)[0];
        return nameValue.substring(nameValue.indexOf('=') + 1);
    }

    private static List<String> attributes(String setCookie) {
        return Arrays.stream(setCookie.split(";")).skip(1).map(String::trim).toList();
    }

    private UUID familyOf(String refreshToken) {
        return jdbc.queryForObject(
                "select family_id from refresh_tokens where token_hash = encode(sha256(?::bytea), 'hex')",
                UUID.class, refreshToken);
    }

    /** The revoked_reason of every token in the family of {@code refreshToken}. */
    private List<String> revokedReasons(String refreshToken) {
        return jdbc.queryForList("""
                select t.revoked_reason from refresh_tokens t
                where t.family_id = (select family_id from refresh_tokens
                                     where token_hash = encode(sha256(?::bytea), 'hex'))""",
                String.class, refreshToken);
    }
}
