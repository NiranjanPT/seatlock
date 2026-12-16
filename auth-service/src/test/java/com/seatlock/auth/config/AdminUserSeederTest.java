package com.seatlock.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.seatlock.auth.domain.RevocationReason;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.RefreshTokenRepository;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.auth.service.AuthMetrics;
import com.seatlock.common.security.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/** The bootstrap admin: created once, its password kept in step with the secret store, no value ever logged. */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class AdminUserSeederTest {

    private static final String EMAIL = "Root@SeatLock.test";
    private static final String PASSWORD = "bootstrap-secret-1";

    @Mock
    private UserRepository users;

    @Mock
    private RefreshTokenRepository refreshTokens;

    private static final Instant NOW = Instant.parse("2026-12-16T10:00:00Z");
    private static final String AUDIT_LINE = "admin password synced from secret store";

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4); // cost 4: fast enough for a unit test

    private AdminUserSeeder seeder(AdminProperties properties) {
        return new AdminUserSeeder(properties, users, refreshTokens, encoder,
                TransactionOperations.withoutTransaction(), Clock.fixed(NOW, ZoneOffset.UTC), new AuthMetrics(meters));
    }

    private static AdminProperties configured() {
        return new AdminProperties(EMAIL, PASSWORD, "Root");
    }

    private double synced() {
        return meters.counter("seatlock.auth.admin.password.synced").count();
    }

    private static User existing(Role role, String passwordHash) {
        User user = new User("Existing", "root@seatlock.test", passwordHash, role);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }

    @Test
    void createsTheAdminWithANormalisedEmailAndAHashedPassword(CapturedOutput output) {
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.empty());
        when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        seeder(configured()).run(null);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("root@seatlock.test");
        assertThat(saved.getValue().getRole()).isEqualTo(Role.ADMIN);
        assertThat(encoder.matches(PASSWORD, saved.getValue().getPasswordHash())).isTrue();
        assertThat(output.getAll()).contains("Created admin account")
                .doesNotContainIgnoringCase("root@seatlock.test").doesNotContain(PASSWORD);
    }

    @Test
    void anAdminWithTheConfiguredPasswordIsNotWritten(CapturedOutput output) {
        User admin = existing(Role.ADMIN, encoder.encode(PASSWORD));
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(admin));

        seeder(configured()).run(null); // every normal restart

        verify(users, never()).saveAndFlush(any());
        verify(users, never()).replacePasswordHash(any(), any(), any(), any());
        verifyNoInteractions(refreshTokens);
        assertThat(synced()).isZero();
        assertThat(output.getAll()).contains("Admin account already exists").doesNotContain(AUDIT_LINE)
                .doesNotContainIgnoringCase("root@seatlock.test").doesNotContain(PASSWORD);
    }

    @Test
    void aRotatedPasswordReplacesTheHashAndEndsTheAdminsSessions(CapturedOutput output) {
        String oldHash = encoder.encode("the-old-password");
        User admin = existing(Role.ADMIN, oldHash);
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(admin));
        when(users.replacePasswordHash(eq(admin.getId()), eq(oldHash), anyString(), eq(NOW))).thenReturn(1);
        when(refreshTokens.revokeAllOfUser(admin.getId(), NOW, RevocationReason.LOGOUT)).thenReturn(3);

        seeder(configured()).run(null);

        ArgumentCaptor<String> newHash = ArgumentCaptor.forClass(String.class);
        verify(users).replacePasswordHash(eq(admin.getId()), eq(oldHash), newHash.capture(), eq(NOW));
        assertThat(encoder.matches(PASSWORD, newHash.getValue())).isTrue();
        assertThat(synced()).isEqualTo(1);
        assertThat(output.getAll()).containsOnlyOnce(AUDIT_LINE + "; 3 refresh tokens revoked")
                .doesNotContainIgnoringCase("root@seatlock.test").doesNotContain(PASSWORD)
                .doesNotContain(oldHash).doesNotContain(newHash.getValue());
    }

    @Test
    void aReplicaThatLosesTheSyncRaceRevokesNothingAndDoesNotAudit(CapturedOutput output) {
        User admin = existing(Role.ADMIN, encoder.encode("the-old-password"));
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(admin));
        when(users.replacePasswordHash(any(), any(), any(), any())).thenReturn(0); // the other replica was first

        seeder(configured()).run(null);

        verifyNoInteractions(refreshTokens);
        assertThat(synced()).isZero();
        assertThat(output.getAll()).contains("synced concurrently").doesNotContain(AUDIT_LINE);
    }

    /** Fail-safe: a missing or empty secret must never change (or lock out) the admin that already exists. */
    @ParameterizedTest
    @CsvSource(nullValues = "null", value = {
            "Root@SeatLock.test, ''", "Root@SeatLock.test, null", "Root@SeatLock.test, '   '",
            "'', bootstrap-secret-1", "null, bootstrap-secret-1", "null, null"})
    void anIncompleteConfigurationNeverTouchesTheExistingAdmin(String email, String password, CapturedOutput output) {
        AdminUserSeeder seeder = seeder(new AdminProperties(email, password, "Root"));

        assertThatCode(() -> seeder.run(null)).doesNotThrowAnyException();

        verifyNoInteractions(users, refreshTokens);
        assertThat(synced()).isZero();
        assertThat(output.getAll()).contains("WARN").contains("an existing one is unchanged").doesNotContain(AUDIT_LINE)
                .doesNotContainIgnoringCase("root@seatlock.test").doesNotContain(PASSWORD);
    }

    @Test
    void anExistingUserWithTheAdminEmailIsNotPromoted(CapturedOutput output) {
        User user = existing(Role.USER, "$2a$04$userHash");
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(user));

        seeder(configured()).run(null);

        verify(users, never()).saveAndFlush(any());
        verify(users, never()).replacePasswordHash(any(), any(), any(), any()); // nor is the password changed
        verifyNoInteractions(refreshTokens);
        assertThat(user.getRole()).isEqualTo(Role.USER);
        assertThat(output.getAll()).contains("was NOT promoted").contains(user.getId().toString())
                .doesNotContainIgnoringCase("root@seatlock.test");
    }

    @Test
    void aReplicaThatLosesTheRaceDoesNotFail() {
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.empty());
        when(users.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("ux_users_email"));

        AdminUserSeeder seeder = seeder(configured());

        // the insert was attempted and lost the race, and startup continues
        assertThatCode(() -> seeder.run(null)).doesNotThrowAnyException();
        verify(users).saveAndFlush(any(User.class));
    }

    @Test
    void nothingIsDoneWhenNotConfigured(CapturedOutput output) {
        seeder(new AdminProperties("", "", "Root")).run(null);

        verifyNoInteractions(users);
        assertThat(output.getAll()).contains("no admin account will be created");
    }

    // ---------------------------------------------------------------- startup validation of AdminProperties

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private Set<String> violations(AdminProperties properties) {
        Set<ConstraintViolation<AdminProperties>> result = validator.validate(properties);
        return result.stream().map(ConstraintViolation::getMessage).collect(Collectors.toSet());
    }

    @Test
    void validSettingsAndEmptySettingsPassValidation() {
        assertThat(violations(configured())).isEmpty();
        assertThat(violations(new AdminProperties("", "", "Root"))).isEmpty();
        assertThat(violations(new AdminProperties(null, null, null))).isEmpty();
    }

    @Test
    void unusableSettingsStopStartup() {
        assertThat(violations(new AdminProperties("not-an-email", PASSWORD, "Root")))
                .containsExactly("ADMIN_EMAIL must be an email address");
        assertThat(violations(new AdminProperties(EMAIL, "short", "Root")))
                .containsExactly("ADMIN_PASSWORD must be at least 8 characters");
        assertThat(violations(new AdminProperties(EMAIL, "é".repeat(40), "Root"))) // 40 chars, 80 bytes
                .containsExactly("ADMIN_PASSWORD must be at most 72 bytes (BCrypt's limit)");
    }
}
