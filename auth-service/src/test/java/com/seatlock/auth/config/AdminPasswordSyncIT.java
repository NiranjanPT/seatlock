package com.seatlock.auth.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.AbstractIntegrationTest;
import com.seatlock.auth.api.dto.LoginRequest;
import com.seatlock.auth.api.dto.RefreshRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.RefreshTokenRepository;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.auth.service.AuthMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

/**
 * A rotation of ADMIN_PASSWORD end to end (P17): "restart with another password" = run the seeder again with other
 * properties, against the real database, then log in over HTTP. Uses its own admin, not the shared one of the context.
 */
@ExtendWith(OutputCaptureExtension.class)
class AdminPasswordSyncIT extends AbstractIntegrationTest {

    private static final String OLD = "old-admin-password";
    private static final String NEW = "new-admin-password";

    @Autowired
    private UserRepository users;
    @Autowired
    private RefreshTokenRepository refreshTokens;
    @Autowired
    private PasswordEncoder encoder;
    @Autowired
    private TransactionOperations transactions;
    @Autowired
    private Clock clock;
    @Autowired
    private AuthMetrics metrics;
    @Autowired
    private MeterRegistry meters;

    @Test
    void aRotationChangesTheLoginAndEndsTheSessions_andCanBeSetBack(CapturedOutput output) {
        String email = uniqueEmail();
        startWith(email, OLD);
        TokenResponse phone = login(email, OLD);
        TokenResponse laptop = login(email, OLD);
        User before = users.findByEmail(email).orElseThrow();
        double syncedBefore = synced();

        startWith(email, OLD); // a plain restart changes nothing
        assertThat(synced()).isEqualTo(syncedBefore);
        assertThat(users.findByEmail(email).orElseThrow().getPasswordHash()).isEqualTo(before.getPasswordHash());

        startWith(email, NEW);

        login(email, NEW);
        assertThat(loginStatus(email, OLD)).isEqualTo(401);
        assertThat(refreshStatus(phone)).isEqualTo(401);
        assertThat(refreshStatus(laptop)).isEqualTo(401);
        assertThat(synced()).isEqualTo(syncedBefore + 1);
        assertThat(users.findByEmail(email).orElseThrow().getUpdatedAt()).isAfter(before.getUpdatedAt());
        assertThat(output.getAll())
                .containsOnlyOnce("admin password synced from secret store; 2 refresh tokens revoked")
                .doesNotContain("reuse detected") // ended on purpose: a stale client, no theft alarm
                .doesNotContain(email).doesNotContain(OLD).doesNotContain(NEW);

        startWith(email, OLD); // and back
        login(email, OLD);
        assertThat(loginStatus(email, NEW)).isEqualTo(401);
    }

    @Test
    void anEmptyPasswordLeavesTheExistingAdminWorking() {
        String email = uniqueEmail();
        startWith(email, OLD);
        TokenResponse session = login(email, OLD);

        startWith(email, "");

        login(email, OLD);
        assertThat(refreshStatus(session)).isEqualTo(200);
    }

    @Test
    void anotherUsersSessionsSurviveARotation() {
        String email = uniqueEmail();
        startWith(email, OLD);
        TokenResponse someoneElse = registerAndLogin(uniqueEmail());

        startWith(email, NEW);

        assertThat(refreshStatus(someoneElse)).isEqualTo(200);
    }

    private void startWith(String email, String password) {
        new AdminUserSeeder(new AdminProperties(email, password, "Rotated Admin"), users, refreshTokens, encoder,
                transactions, clock, metrics).run(null);
    }

    private double synced() {
        return meters.counter("seatlock.auth.admin.password.synced").count();
    }

    private int loginStatus(String email, String password) {
        return client.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .body(new LoginRequest(email, password)).exchange().returnResult().getStatus().value();
    }

    private int refreshStatus(TokenResponse tokens) {
        return client.post().uri("/api/v1/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                .body(new RefreshRequest(tokens.refreshToken())).exchange().returnResult().getStatus().value();
    }
}
