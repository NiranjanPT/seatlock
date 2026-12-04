package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.api.dto.RefreshRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.service.RefreshTokenHousekeeping;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

/** Housekeeping deletes expired refresh tokens and leaves usable ones alone. */
class RefreshTokenHousekeepingIT extends AbstractIntegrationTest {

    @Autowired
    private RefreshTokenHousekeeping housekeeping;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void deletesExpiredTokensOnly() {
        String email = uniqueEmail();
        register("Housekeeping", email, PASSWORD);
        TokenResponse expiring = login(email, PASSWORD);
        TokenResponse active = login(email, PASSWORD);
        UUID userId = jdbc.queryForObject("select id from users where email = ?", UUID.class, email);
        // Age one session's token past its expiry
        jdbc.update("""
                update refresh_tokens set created_at = now() - interval '8 days', expires_at = now() - interval '1 day'
                where id = (select id from refresh_tokens where user_id = ? order by created_at limit 1)""", userId);

        housekeeping.run();

        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where user_id = ?", Integer.class, userId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where expires_at < now()", Integer.class))
                .isZero();
        // The surviving session still works; the deleted one is now simply unknown
        client.post().uri("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshRequest(active.refreshToken()))
                .exchange()
                .expectStatus().isOk();
        client.post().uri("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshRequest(expiring.refreshToken()))
                .exchange()
                .expectStatus().isUnauthorized();
    }
}
