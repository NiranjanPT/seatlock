package com.seatlock.gateway;

import static com.seatlock.gateway.support.BackendStubs.AUTH;
import static com.seatlock.gateway.support.BackendStubs.BOOKING;
import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.support.AbstractGatewayIT;
import com.seatlock.gateway.support.BackendStubs;
import com.seatlock.gateway.support.TestTokens;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Redis token buckets (limits from application-test.yml): auth 3 requests then 1 per 3 s, booking writes 2
 * then 1 per 2 s, default 20 then 1 per 2 s. Redis is flushed before each test, so every test starts with full buckets.
 */
class RateLimitIT extends AbstractGatewayIT {

    @Test
    void hammeringLoginGets429ProblemWithRetryAfter() {
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            statuses.add(login(null));
        }

        assertThat(statuses).containsExactly(200, 200, 200, 429, 429);
        assertThat(BackendStubs.requests(AUTH)).as("refused attempts never reach auth").hasSize(3);

        client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange()
                .expectStatus().isEqualTo(429)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "3")
                // Fewer tokens left than a login costs (3). Not exactly 0: the bucket refills 1 token per whole second,
                // so on a slow machine a refill can land between the attempts above and this one.
                .expectHeader().value("X-RateLimit-Remaining",
                        remaining -> assertThat(Integer.parseInt(remaining)).isBetween(0, 2))
                .expectBody()
                .jsonPath("$.type").isEqualTo("urn:seatlock:problem:rate-limited")
                .jsonPath("$.status").isEqualTo(429)
                .jsonPath("$.correlationId").isNotEmpty();
    }

    @Test
    void spoofedXForwardedForDoesNotBuyAFreshBucket() {
        for (int i = 0; i < 3; i++) {
            assertThat(login("203.0.113." + i)).isEqualTo(200);
        }
        assertThat(login("198.51.100.7")).as("trusted-proxies=0: the header is ignored").isEqualTo(429);
    }

    /** P17 W4: anyone can register accounts, so a token must never buy another login bucket. Test burst: 3 logins. */
    @Test
    void loginsWithTwoUsersTokensFromOneIpShareOneBucket() {
        String alice = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));
        String bob = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));

        assertThat(authPost("login", alice)).isEqualTo(200);
        assertThat(authPost("login", bob)).isEqualTo(200);
        assertThat(authPost("login", alice)).isEqualTo(200);

        assertThat(authPost("login", bob)).as("bob made 1 attempt, but the IP made 3").isEqualTo(429);
        assertThat(authPost("login", alice)).isEqualTo(429);
        assertThat(BackendStubs.requests(AUTH)).as("refused attempts never reach auth").hasSize(3);
    }

    @Test
    void aValidTokenAddsNoAttemptsToAnExhaustedIp() {
        for (int i = 0; i < 3; i++) {
            assertThat(login(null)).isEqualTo(200);
        }
        assertThat(login(null)).isEqualTo(429);

        String fresh = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));
        assertThat(authPost("login", fresh)).as("login with a fresh user's token").isEqualTo(429);
        assertThat(authPost("register", fresh)).as("register shares the bucket").isEqualTo(429);
        assertThat(BackendStubs.requests(AUTH)).hasSize(3);
    }

    @Test
    void loginBucketIsSeparateFromBrowsing() {
        for (int i = 0; i < 3; i++) {
            login(null);
        }
        assertThat(login(null)).isEqualTo(429);

        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();
    }

    @Test
    void authenticatedRequestsAreLimitedPerUserNotPerIp() {
        String alice = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));
        String bob = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));

        assertThat(hold(alice)).isEqualTo(200);
        assertThat(hold(alice)).isEqualTo(200);
        assertThat(hold(alice)).as("alice used her booking-writes burst of 2").isEqualTo(429);

        assertThat(hold(bob)).as("same IP, different user: own bucket").isEqualTo(200);
        assertThat(BackendStubs.requests(BOOKING)).hasSize(3);
    }

    @Test
    void defaultBucketAppliesToReadsPerUser() {
        String alice = TestTokens.bearer(TestTokens.user(UUID.randomUUID()));
        for (int i = 0; i < 20; i++) {
            client.get().uri("/api/v1/bookings/me").header(HttpHeaders.AUTHORIZATION, alice)
                    .exchange().expectStatus().isOk();
        }
        client.get().uri("/api/v1/bookings/me").header(HttpHeaders.AUTHORIZATION, alice)
                .exchange().expectStatus().isEqualTo(429).expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "2");

        // An anonymous caller from the same IP has its own (IP) bucket
        client.get().uri("/api/v1/movies").exchange().expectStatus().isOk();
    }

    @Test
    void allowedResponsesTellClientsHowMuchIsLeft() {
        client.get().uri("/api/v1/movies")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-RateLimit-Remaining", "38")
                .expectHeader().valueEquals("X-RateLimit-Burst-Capacity", "40")
                .expectHeader().valueEquals("X-RateLimit-Requested-Tokens", "2");
    }

    private int login(String forwardedFor) {
        return client.post().uri("/api/v1/auth/login")
                .headers(h -> {
                    if (forwardedFor != null) {
                        h.set("X-Forwarded-For", forwardedFor);
                    }
                })
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"email\":\"a@b.c\",\"password\":\"x\"}")
                .exchange()
                .returnResult(Void.class).getStatus().value();
    }

    private int authPost(String endpoint, String authorization) {
        return client.post().uri("/api/v1/auth/" + endpoint)
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"email\":\"a@b.c\",\"password\":\"x\"}")
                .exchange()
                .returnResult(Void.class).getStatus().value();
    }

    private int hold(String authorization) {
        return client.post().uri("/api/v1/shows/s1/holds")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(MediaType.APPLICATION_JSON).bodyValue("{\"seatIds\":[\"A1\"]}")
                .exchange()
                .returnResult(Void.class).getStatus().value();
    }
}
