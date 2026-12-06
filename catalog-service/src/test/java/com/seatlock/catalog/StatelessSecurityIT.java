package com.seatlock.catalog;

import com.seatlock.catalog.api.dto.TheatreRequest;
import org.springframework.http.MediaType;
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
        // a state-changing admin request, accepted without any CSRF token because the credential is the header
        client.post().uri("/api/v1/theatres")
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Theatre " + unique(), "Stateless City " + unique(), "1 Test Street"))
                .exchange()
                .expectStatus().isCreated()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE);
    }

    @Test
    void aSessionCookieAloneDoesNotAuthenticate() {
        client.post().uri("/api/v1/theatres")
                .cookie("JSESSIONID", "forged-session-id")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new TheatreRequest("Theatre " + unique(), "Stateless City " + unique(), "1 Test Street"))
                .exchange()
                .expectStatus().isUnauthorized();
    }
}
