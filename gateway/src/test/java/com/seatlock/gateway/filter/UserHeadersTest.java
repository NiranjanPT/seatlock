package com.seatlock.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.common.security.Role;
import com.seatlock.common.security.jwt.AccessTokenClaims;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class UserHeadersTest {

    @Test
    void stripsEveryXUserHeaderInAnyCaseAndKeepsTheRest() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-User-Id", "spoofed");
        headers.add("x-user-roles", "ADMIN");
        headers.add("X-USER-EMAIL", "a@b.c");
        headers.add("Authorization", "Bearer t");
        headers.add("X-Username-Hint", "kept: no dash after user");

        UserHeaders.strip(headers);

        assertThat(headers.headerNames()).containsExactlyInAnyOrder("Authorization", "X-Username-Hint");
    }

    @Test
    void replaceSetsTheIdentityFromVerifiedClaims() {
        UUID userId = UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-User-Id", "spoofed");
        headers.add("X-User-Id", "spoofed-again");

        UserHeaders.replace(headers, new AccessTokenClaims(userId, "a@b.c", "A", Role.ADMIN, "jti",
                Instant.now(), Instant.now().plusSeconds(60)));

        assertThat(headers.get("X-User-Id")).containsExactly(userId.toString());
        assertThat(headers.get("X-User-Roles")).containsExactly("ADMIN");
    }

    @Test
    void replaceWithoutClaimsOnlyStrips() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-User-Id", "spoofed");

        UserHeaders.replace(headers, null);

        assertThat(headers.headerNames()).isEmpty();
    }
}
