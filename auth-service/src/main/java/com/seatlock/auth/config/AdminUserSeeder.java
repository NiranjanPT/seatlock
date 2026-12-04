package com.seatlock.auth.config;

import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.auth.service.AuthService;
import com.seatlock.common.security.Role;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Creates the first ADMIN account at startup if it does not exist yet, because nobody can promote users to admin
 * without an admin. It never changes an existing account, so restarts and multiple replicas are safe.
 */
@Component
class AdminUserSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminUserSeeder.class);

    private final AdminProperties admin;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    AdminUserSeeder(AdminProperties admin, UserRepository users, PasswordEncoder passwordEncoder) {
        this.admin = admin;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!admin.isConfigured()) {
            log.warn("ADMIN_EMAIL / ADMIN_PASSWORD not set: no admin account will be created");
            return;
        }
        String email = AuthService.normaliseEmail(admin.email());
        Optional<User> existing = users.findByEmail(email);
        if (existing.isPresent()) {
            // Never the email itself: logs must not contain personal data (it would end up in the log store)
            if (existing.get().getRole() == Role.ADMIN) {
                log.info("Admin account already exists");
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
}
