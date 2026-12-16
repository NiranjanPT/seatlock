package com.seatlock.auth.config;

import com.seatlock.auth.domain.RevocationReason;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.RefreshTokenRepository;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.auth.service.AuthMetrics;
import com.seatlock.auth.service.AuthService;
import com.seatlock.common.security.Role;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Creates the first ADMIN account at startup if it does not exist yet, because nobody can promote users to admin
 * without an admin.
 *
 * <p><b>Password rotation (P17):</b> the secret store is the source of truth for this one account. If the admin exists
 * but {@code ADMIN_PASSWORD} no longer matches the stored hash, the hash is replaced and all the admin's sessions are
 * ended, in one transaction. So a rotation is: change the secret, restart auth-service. There is no API that changes a
 * password, so nothing a person set can be overwritten.
 *
 * <p>Fail-safe: with {@code ADMIN_EMAIL} or {@code ADMIN_PASSWORD} empty, nothing is created and an existing admin is
 * left alone (a broken secret must not lock the admin out). An account that is not an ADMIN is never touched.
 */
@Component
class AdminUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminUserSeeder.class);

    private final AdminProperties admin;
    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordEncoder passwordEncoder;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final AuthMetrics metrics;

    AdminUserSeeder(AdminProperties admin, UserRepository users, RefreshTokenRepository refreshTokens,
            PasswordEncoder passwordEncoder, TransactionOperations transactions, Clock clock, AuthMetrics metrics) {
        this.admin = admin;
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.passwordEncoder = passwordEncoder;
        this.transactions = transactions;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!admin.isConfigured()) {
            log.warn("ADMIN_EMAIL / ADMIN_PASSWORD not set: no admin account will be created, an existing one is unchanged");
            return;
        }
        String email = AuthService.normaliseEmail(admin.email());
        Optional<User> existing = users.findByEmail(email);
        if (existing.isPresent()) {
            // Never the email itself: logs must not contain personal data (it would end up in the log store)
            if (existing.get().getRole() == Role.ADMIN) {
                syncPassword(existing.get());
            } else {
                // Someone registered this email as a normal user first. Promoting them automatically would hand admin
                // rights to whoever got there first, so it is left alone and reported instead.
                log.warn("ADMIN_EMAIL belongs to an existing non-admin account {}; it was NOT promoted. "
                        + "Use another ADMIN_EMAIL.", existing.get().getId());
            }
            return;
        }
        try {
            User created = users.saveAndFlush(
                    new User(admin.name(), email, passwordEncoder.encode(admin.password()), Role.ADMIN));
            log.info("Created admin account {}", created.getId());
        } catch (DataIntegrityViolationException e) {
            // Another replica starting at the same moment created it first
            log.info("Admin account was created concurrently");
        }
    }

    /** Makes the configured password the admin's password, if it is not already. */
    private void syncPassword(User existing) {
        if (passwordEncoder.matches(admin.password(), existing.getPasswordHash())) {
            log.info("Admin account already exists");
            return;
        }
        String newHash = passwordEncoder.encode(admin.password()); // slow: before the transaction
        Instant now = clock.instant();
        // Both or neither: a new password with the old sessions still open would be half a rotation
        Integer revoked = transactions.execute(status ->
                users.replacePasswordHash(existing.getId(), existing.getPasswordHash(), newHash, now) == 1
                        ? refreshTokens.revokeAllOfUser(existing.getId(), now, RevocationReason.LOGOUT)
                        : null);
        if (revoked == null) {
            log.info("Admin password was synced concurrently by another replica");
            return;
        }
        // The audit line, after the commit: it never reports a change that was rolled back. No value, no email.
        log.info("admin password synced from secret store; {} refresh tokens revoked", revoked);
        metrics.adminPasswordSynced();
    }
}
