package com.seatlock.auth.service;

import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.UserRepository;
import com.seatlock.common.security.Role;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration and login. */
@Service
public class AuthService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;

    /**
     * A real BCrypt hash that matches no password anyone will type. Login checks against it when the email is
     * unknown, so "no such user" takes as long as "wrong password" and response times do not reveal which emails
     * are registered (Spring's DaoAuthenticationProvider uses the same trick).
     */
    private final String dummyPasswordHash;

    public AuthService(UserRepository users, PasswordEncoder passwordEncoder, TokenService tokenService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.dummyPasswordHash = passwordEncoder.encode("dummy-password-used-only-for-timing");
    }

    /**
     * Emails are compared case-insensitively: {@code Asha@Example.com} and {@code asha@example.com} are one account.
     * Normalising before every store and lookup keeps the unique index simple.
     */
    public static String normaliseEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Creates a USER account.
     *
     * @throws EmailAlreadyRegisteredException if the email is taken
     */
    @Transactional
    public User register(String name, String email, String rawPassword) {
        String normalisedEmail = normaliseEmail(email);
        if (users.existsByEmail(normalisedEmail)) {
            throw new EmailAlreadyRegisteredException(normalisedEmail);
        }
        try {
            // saveAndFlush runs the INSERT now, so a unique-index violation surfaces here and not at commit time
            return users.saveAndFlush(
                    new User(name.trim(), normalisedEmail, passwordEncoder.encode(rawPassword), Role.USER));
        } catch (DataIntegrityViolationException e) {
            // Two registrations for the same email raced past existsByEmail; the unique index stopped the second
            throw new EmailAlreadyRegisteredException(normalisedEmail);
        }
    }

    /**
     * Checks the credentials and starts a new session (token family).
     *
     * @throws InvalidCredentialsException for an unknown email or a wrong password (deliberately indistinguishable)
     */
    @Transactional
    public TokenPair login(String email, String rawPassword) {
        Optional<User> user = users.findByEmail(normaliseEmail(email));
        if (user.isEmpty()) {
            passwordEncoder.matches(rawPassword, dummyPasswordHash); // equalise timing, result ignored
            throw new InvalidCredentialsException();
        }
        if (!passwordEncoder.matches(rawPassword, user.get().getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        return tokenService.issueFor(user.get());
    }
}
