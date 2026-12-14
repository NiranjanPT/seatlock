package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.api.dto.LoginRequest;
import com.seatlock.auth.api.dto.LogoutRequest;
import com.seatlock.auth.api.dto.RefreshRequest;
import com.seatlock.auth.api.dto.RegisterRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.config.JwtProperties;
import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.AccessTokenClaims;
import com.seatlock.common.security.jwt.JwtService;
import com.seatlock.common.web.CorrelationIds;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/** The register → login → me → refresh → logout flow over real HTTP against a real PostgreSQL. */
class AuthFlowIT extends AbstractIntegrationTest {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_OBJECT =
            new ParameterizedTypeReference<>() {
            };

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry meters;

    @Nested
    class Register {

        @Test
        void returns201WithTheProfileAndNoPassword() {
            String email = uniqueEmail();

            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RegisterRequest("  Asha Rao ", email.toUpperCase(), PASSWORD))
                    .exchange()
                    .expectStatus().isCreated()
                    .expectHeader().location("/api/v1/users/me")
                    .expectBody()
                    .jsonPath("$.id").isNotEmpty()
                    .jsonPath("$.name").isEqualTo("Asha Rao")
                    .jsonPath("$.email").isEqualTo(email) // normalised to lower case
                    .jsonPath("$.role").isEqualTo("USER")
                    .jsonPath("$.createdAt").isNotEmpty()
                    .jsonPath("$.password").doesNotExist()
                    .jsonPath("$.passwordHash").doesNotExist();
        }

        /** No mass assignment: the request DTO has no role, so a "role" in the JSON is ignored. */
        @Test
        void aRoleInTheRequestBodyIsIgnored() {
            String email = uniqueEmail();

            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("name", "Sneaky", "email", email, "password", PASSWORD, "role", "ADMIN"))
                    .exchange()
                    .expectStatus().isCreated()
                    .expectBody().jsonPath("$.role").isEqualTo("USER");

            assertThat(jwtService.parseAccessToken(login(email, PASSWORD).accessToken()).role()).isEqualTo(Role.USER);
        }

        @Test
        void sameEmailInDifferentCaseReturns409() {
            String email = uniqueEmail();
            register("First", email, PASSWORD);

            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RegisterRequest("Second", email.toUpperCase(), PASSWORD))
                    .exchange()
                    .expectStatus().isEqualTo(409)
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:email-already-registered")
                    .jsonPath("$.status").isEqualTo(409);
        }

        @Test
        void invalidBodyReturns400WithAnErrorPerField() {
            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RegisterRequest(" ", "not-an-email", "short"))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:validation-failed")
                    .jsonPath("$.errors.name").exists()
                    .jsonPath("$.errors.email").exists()
                    .jsonPath("$.errors.password").exists();
        }

        @Test
        void passwordLongerThan72BytesIsRejectedEvenIfUnder72Characters() {
            String fortyEmoji = "😀".repeat(40); // 40 characters, 160 bytes in UTF-8

            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RegisterRequest("Emoji", uniqueEmail(), fortyEmoji))
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.errors.password").isEqualTo("must be at most 72 bytes");
        }

        @Test
        void malformedJsonReturns400Problem() {
            client.post().uri("/api/v1/auth/register")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{not json")
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);
        }
    }

    @Nested
    class Login {

        @Test
        void returnsAnAccessAndARefreshToken() {
            String email = uniqueEmail();
            register("Asha", email, PASSWORD);

            TokenResponse tokens = login(email, PASSWORD);

            assertThat(tokens.tokenType()).isEqualTo("Bearer");
            assertThat(tokens.expiresIn()).isEqualTo(15 * 60);
            assertThat(tokens.refreshExpiresIn()).isEqualTo(7 * 24 * 60 * 60);
            assertThat(tokens.refreshToken()).isNotBlank();

            AccessTokenClaims claims = jwtService.parseAccessToken(tokens.accessToken());
            assertThat(claims.email()).isEqualTo(email);
            assertThat(claims.name()).isEqualTo("Asha");
            assertThat(claims.role()).isEqualTo(Role.USER);
        }

        @Test
        void wrongPasswordAndUnknownEmailGiveTheSame401() {
            String email = uniqueEmail();
            register("Asha", email, PASSWORD);
            double failuresBefore = loginFailures();

            String wrongPassword = loginFailureBody(email, "wrong-password");
            String unknownEmail = loginFailureBody(uniqueEmail(), PASSWORD);
            assertThat(loginFailures() - failuresBefore).isEqualTo(2); // seatlock_auth_logins_total{outcome=failure}

            assertThat(wrongPassword).contains("urn:seatlock:problem:invalid-credentials");
            // Identical apart from nothing: the caller cannot tell which emails exist. Both requests send the same
            // X-Correlation-Id, because every problem echoes the request's id.
            assertThat(unknownEmail).isEqualTo(wrongPassword);
        }

        private double loginFailures() {
            return meters.get("seatlock.auth.logins").tag("outcome", "failure").counter().count();
        }

        private String loginFailureBody(String email, String password) {
            return client.post().uri("/api/v1/auth/login")
                    .header(CorrelationIds.HEADER, "same-id-for-both-login-failures")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new LoginRequest(email, password))
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody(String.class).returnResult().getResponseBody();
        }
    }

    @Nested
    class Me {

        @Test
        void returnsTheProfileForAValidAccessToken() {
            String email = uniqueEmail();
            TokenResponse tokens = registerAndLogin(email);

            client.get().uri("/api/v1/users/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.accessToken())
                    .exchange()
                    .expectStatus().isOk()
                    .expectBody()
                    .jsonPath("$.email").isEqualTo(email)
                    .jsonPath("$.role").isEqualTo("USER");
        }

        @Test
        void withoutATokenReturns401Problem() {
            client.get().uri("/api/v1/users/me")
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .expectBody()
                    .jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized")
                    .jsonPath("$.instance").isEqualTo("/api/v1/users/me");
        }

        @Test
        void withATamperedTokenReturns401() {
            String token = registerAndLogin(uniqueEmail()).accessToken();
            String tampered = token.substring(0, token.length() - 4) + "AAAA";

            client.get().uri("/api/v1/users/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + tampered)
                    .exchange()
                    .expectStatus().isUnauthorized();
        }

        @Test
        void withAnExpiredTokenReturns401() {
            // Issued 16 minutes ago with the real secret: correctly signed, but its 15 minutes are over
            JwtService issuedEarlier = new JwtService(jwtProperties.secret(), jwtProperties.issuer(),
                    jwtProperties.accessTokenTtl(), Clock.fixed(Instant.now().minusSeconds(16 * 60), ZoneOffset.UTC));
            String expired = issuedEarlier.createAccessToken(UUID.randomUUID(), "x@example.com", "X", Role.USER);

            client.get().uri("/api/v1/users/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:unauthorized");
        }

        @Test
        void xUserHeadersAreNotTrustedOnTheirOwn() {
            client.get().uri("/api/v1/users/me")
                    .header("X-User-Id", "0193a5c0-0000-7000-8000-000000000001")
                    .header("X-User-Roles", "ADMIN")
                    .exchange()
                    .expectStatus().isUnauthorized();
        }
    }

    @Nested
    class Refresh {

        @Test
        void returnsANewWorkingTokenPair() {
            TokenResponse first = registerAndLogin(uniqueEmail());

            TokenResponse second = refresh(first.refreshToken());

            assertThat(second.refreshToken()).isNotEqualTo(first.refreshToken());
            assertThat(second.accessToken()).isNotEqualTo(first.accessToken());
            client.get().uri("/api/v1/users/me")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + second.accessToken())
                    .exchange()
                    .expectStatus().isOk();
        }

        @Test
        void reusingARotatedTokenAfterTheGraceWindowRevokesTheWholeSession() {
            TokenResponse first = registerAndLogin(uniqueEmail());
            TokenResponse second = refresh(first.refreshToken());
            rotatedSecondsAgo(first.refreshToken(), 11); // the 10 s reuse grace is over

            // An attacker replays the old token: rejected...
            expectRefreshRejected(first.refreshToken());
            // ...and the legitimate newer token is revoked too, so the stolen chain is dead
            expectRefreshRejected(second.refreshToken());
            assertThat(revokedReasons(first.refreshToken())).containsExactlyInAnyOrder("ROTATED", "REUSE");
        }

        /** P16 F-J1: a reload racing its own refresh sends the old token again within one round trip. */
        @Test
        void reusingARotatedTokenInsideTheGraceIsAcceptedOnceThenRevokesTheWholeSession() {
            TokenResponse first = registerAndLogin(uniqueEmail());
            TokenResponse second = refresh(first.refreshToken());
            double reusesBefore = counter("seatlock.auth.refresh.reuse");
            double gracesBefore = counter("seatlock.auth.refresh.grace");

            // The same old token again, inside the window: accepted once, a fresh successor in the same family
            TokenResponse third = refresh(first.refreshToken());
            assertThat(third.refreshToken()).isNotIn(first.refreshToken(), second.refreshToken());
            assertThat(familyOf(third.refreshToken())).isEqualTo(familyOf(first.refreshToken()));
            assertThat(revokedReasons(first.refreshToken())).containsOnlyOnce("ROTATED").containsNull();
            assertThat(counter("seatlock.auth.refresh.grace")).isEqualTo(gracesBefore + 1);
            assertThat(counter("seatlock.auth.refresh.reuse")).isEqualTo(reusesBefore);

            // A second reuse inside the window is reuse: the whole family dies, both successors included
            expectRefreshRejected(first.refreshToken());
            expectRefreshRejected(second.refreshToken());
            expectRefreshRejected(third.refreshToken());
            assertThat(revokedReasons(first.refreshToken())).containsExactlyInAnyOrder("ROTATED", "REUSE", "REUSE");
            assertThat(counter("seatlock.auth.refresh.reuse")).isEqualTo(reusesBefore + 1);
        }

        @Test
        void aRotatedTokenGetsNoGraceAfterLogout() {
            TokenResponse first = registerAndLogin(uniqueEmail());
            TokenResponse second = refresh(first.refreshToken());
            client.post().uri("/api/v1/auth/logout")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new LogoutRequest(second.refreshToken()))
                    .exchange()
                    .expectStatus().isNoContent();

            // Inside the window, but the session is over: the grace never revives a logged-out family
            expectRefreshRejected(first.refreshToken());
            assertThat(revokedReasons(first.refreshToken())).containsExactlyInAnyOrder("ROTATED", "LOGOUT");
        }

        @Test
        void expiredTokenReturns401Problem() {
            String email = uniqueEmail();
            TokenResponse tokens = registerAndLogin(email);
            jdbc.update("""
                    update refresh_tokens set expires_at = now() - interval '1 minute'
                    where user_id = (select id from users where email = ?)""", email);

            client.post().uri("/api/v1/auth/refresh")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RefreshRequest(tokens.refreshToken()))
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-refresh-token");
        }

        @Test
        void unknownTokenReturns401Problem() {
            client.post().uri("/api/v1/auth/refresh")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RefreshRequest("this-token-was-never-issued"))
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-refresh-token");
        }

        /** Two refreshes with one token at the same moment (a reload): one rotation, one grace, both 200. */
        @Test
        void twoConcurrentRefreshesWithOneTokenBothSucceedInTheSameFamily() throws Exception {
            String refreshToken = registerAndLogin(uniqueEmail()).refreshToken();

            List<RefreshResult> results = refreshConcurrently(refreshToken, 2);

            assertThat(results).extracting(RefreshResult::status).containsExactly(200, 200);
            List<String> successors = results.stream().map(RefreshResult::refreshToken).toList();
            assertThat(successors).doesNotHaveDuplicates().doesNotContain(refreshToken);
            assertThat(successors).allSatisfy(t -> assertThat(familyOf(t)).isEqualTo(familyOf(refreshToken)));
            // Exactly one rotation and one grace use on the presented token; nothing revoked for reuse
            assertThat(revokedReasons(refreshToken)).containsOnlyOnce("ROTATED").doesNotContain("REUSE");
            assertThat(jdbc.queryForObject("""
                    select count(*) from refresh_tokens
                    where token_hash = encode(sha256(?::bytea), 'hex') and reuse_grace_used_at is not null""",
                    Integer.class, refreshToken)).isEqualTo(1);
            refresh(successors.getFirst()); // the session lives on
        }

        /**
         * Ten copies of one token at once is not a reload but a replay: exactly one rotation and one grace succeed,
         * the third copy is reuse, and the whole family (both successors too) is revoked.
         */
        @Test
        void tenConcurrentRefreshesWithOneTokenRevokeTheFamily() throws Exception {
            String refreshToken = registerAndLogin(uniqueEmail()).refreshToken();

            List<RefreshResult> results = refreshConcurrently(refreshToken, 10);

            assertThat(results).extracting(RefreshResult::status).containsOnly(200, 401);
            assertThat(results).filteredOn(r -> r.status() == 200).hasSize(2);
            assertThat(revokedReasons(refreshToken)).doesNotContainNull().contains("REUSE");
            results.stream().filter(r -> r.status() == 200)
                    .forEach(r -> expectRefreshRejected(r.refreshToken()));
        }
    }

    @Nested
    class Logout {

        @Test
        void revokesTheSessionAndIsIdempotent() {
            TokenResponse tokens = registerAndLogin(uniqueEmail());

            logout(tokens.refreshToken());
            expectRefreshRejected(tokens.refreshToken());
            logout(tokens.refreshToken()); // second logout: still 204
            // The stale refresh after logout was not mistaken for reuse
            assertThat(revokedReasons(tokens.refreshToken())).containsExactly("LOGOUT");
        }

        @Test
        void unknownTokenStillReturns204() {
            logout("this-token-was-never-issued");
        }

        @Test
        void onlyEndsTheSessionItBelongsTo() {
            String email = uniqueEmail();
            register("Two Devices", email, PASSWORD);
            TokenResponse laptop = login(email, PASSWORD);
            TokenResponse phone = login(email, PASSWORD);

            logout(laptop.refreshToken());

            expectRefreshRejected(laptop.refreshToken());
            refresh(phone.refreshToken()); // the phone's session is unaffected
        }

        @Test
        void emptyBodyReturns400() {
            client.post().uri("/api/v1/auth/logout")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of())
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.errors.refreshToken").exists();
        }

        private void logout(String refreshToken) {
            client.post().uri("/api/v1/auth/logout")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new LogoutRequest(refreshToken))
                    .exchange()
                    .expectStatus().isNoContent();
        }
    }

    private record RefreshResult(int status, String refreshToken) {
    }

    /** Sends {@code threads} refreshes with the same token, released at the same moment by a latch. */
    private List<RefreshResult> refreshConcurrently(String refreshToken, int threads) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<RefreshResult>> calls = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            calls.add(() -> {
                start.await(); // release all requests at the same moment
                var result = client.post().uri("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(new RefreshRequest(refreshToken))
                        .exchange()
                        .expectBody(JSON_OBJECT) // a TokenResponse on 200, a ProblemDetail on 401
                        .returnResult();
                int status = result.getStatus().value();
                return new RefreshResult(status, status == 200 ? (String) result.getResponseBody().get("refreshToken")
                        : null);
            });
        }
        List<RefreshResult> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<RefreshResult>> futures = calls.stream().map(pool::submit).toList();
            start.countDown();
            for (Future<RefreshResult> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }

    /** Moves the rotation of {@code refreshToken} into the past, as if it had happened {@code seconds} ago. */
    private void rotatedSecondsAgo(String refreshToken, int seconds) {
        assertThat(jdbc.update("""
                update refresh_tokens set revoked_at = revoked_at - make_interval(secs => ?)
                where token_hash = encode(sha256(?::bytea), 'hex') and revoked_reason = 'ROTATED'""",
                seconds, refreshToken)).isEqualTo(1);
    }

    private UUID familyOf(String refreshToken) {
        return jdbc.queryForObject(
                "select family_id from refresh_tokens where token_hash = encode(sha256(?::bytea), 'hex')",
                UUID.class, refreshToken);
    }

    private double counter(String name) {
        return meters.get(name).counter().count();
    }

    private TokenResponse refresh(String refreshToken) {
        return client.post().uri("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshRequest(refreshToken))
                .exchange()
                .expectStatus().isOk()
                .expectBody(TokenResponse.class)
                .returnResult()
                .getResponseBody();
    }

    /** The revoked_reason of every token in the family of {@code refreshToken}. */
    private List<String> revokedReasons(String refreshToken) {
        return jdbc.queryForList("""
                select t.revoked_reason from refresh_tokens t
                where t.family_id = (select family_id from refresh_tokens
                                     where token_hash = encode(sha256(?::bytea), 'hex'))""",
                String.class, refreshToken);
    }

    private void expectRefreshRejected(String refreshToken) {
        client.post().uri("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshRequest(refreshToken))
                .exchange()
                .expectStatus().isUnauthorized();
    }
}
