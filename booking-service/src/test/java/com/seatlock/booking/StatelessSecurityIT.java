package com.seatlock.booking;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/**
 * The API is stateless: authentication comes only from the {@code Authorization: Bearer} header on each request, the
 * server never creates an HTTP session, so it never sets a session cookie (JSESSIONID). This is what makes disabling
 * Spring Security's CSRF protection safe (SecurityConfig, Sonar java:S4502): a CSRF attack works by making the victim's
 * browser send a credential it attaches automatically (a cookie), and here no cookie is ever a credential.
 */
class StatelessSecurityIT extends AbstractIntegrationTest {

    @Test
    void anAuthenticatedRequestCreatesNoSessionCookie() {
        client.get().uri("/api/v1/bookings/me")
                .header(HttpHeaders.AUTHORIZATION, bearer(tokenFor(UUID.randomUUID())))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE);
    }

    @Test
    void aSessionCookieAloneDoesNotAuthenticate() {
        client.get().uri("/api/v1/bookings/me")
                .cookie("JSESSIONID", "forged-session-id")
                .exchange()
                .expectStatus().isUnauthorized();
    }
}
