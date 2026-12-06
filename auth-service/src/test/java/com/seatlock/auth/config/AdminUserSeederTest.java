package com.seatlock.auth.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.common.security.Role;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/** The bootstrap admin: created once, never changed afterwards, and never logged. */
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class AdminUserSeederTest {

    private static final String EMAIL = "Root@SeatLock.test";
    private static final String PASSWORD = "bootstrap-secret-1";

    @Mock
    private UserRepository users;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4); // cost 4: fast enough for a unit test

    private AdminUserSeeder seeder(AdminProperties properties) {
        return new AdminUserSeeder(properties, users, encoder);
    }

    private static AdminProperties configured() {
        return new AdminProperties(EMAIL, PASSWORD, "Root");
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
    void anExistingAdminIsNeverChanged(CapturedOutput output) {
        User admin = existing(Role.ADMIN, "$2a$04$unchangedHash");
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(admin));

        seeder(configured()).run(null); // e.g. a restart with a different ADMIN_PASSWORD

        verify(users, never()).saveAndFlush(any());
        assertThat(admin.getPasswordHash()).isEqualTo("$2a$04$unchangedHash");
        assertThat(output.getAll()).contains("Admin account already exists")
                .doesNotContainIgnoringCase("root@seatlock.test").doesNotContain(PASSWORD);
    }

    @Test
    void anExistingUserWithTheAdminEmailIsNotPromoted(CapturedOutput output) {
        User user = existing(Role.USER, "$2a$04$userHash");
        when(users.findByEmail("root@seatlock.test")).thenReturn(Optional.of(user));

        seeder(configured()).run(null);

        verify(users, never()).saveAndFlush(any());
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
