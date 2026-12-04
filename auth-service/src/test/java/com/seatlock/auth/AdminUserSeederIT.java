package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** application-test.yml sets ADMIN_EMAIL/ADMIN_PASSWORD equivalents, so an admin must exist after startup. */
class AdminUserSeederIT extends AbstractIntegrationTest {

    @Autowired
    private UserRepository users;

    @Autowired
    private JwtService jwtService;

    @Test
    void seededAdminCanLogInAndGetsTheAdminRole() {
        // Configured as "Admin@SeatLock.test": stored normalised, and login is case-insensitive
        assertThat(users.findByEmail("admin@seatlock.test")).hasValueSatisfying(
                admin -> assertThat(admin.getRole()).isEqualTo(Role.ADMIN));

        TokenResponse tokens = login("ADMIN@seatlock.test", "admin-test-password");

        assertThat(jwtService.parseAccessToken(tokens.accessToken()).role()).isEqualTo(Role.ADMIN);
        client.get().uri("/api/v1/users/me")
                .header("Authorization", "Bearer " + tokens.accessToken())
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.role").isEqualTo("ADMIN");
    }
}
