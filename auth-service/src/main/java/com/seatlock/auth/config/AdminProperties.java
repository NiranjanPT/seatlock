package com.seatlock.auth.config;

import com.seatlock.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.admin.*}: the bootstrap ADMIN account, from {@code ADMIN_EMAIL} / {@code ADMIN_PASSWORD}.
 * There are no defaults: a default admin password in the code would be a well-known backdoor.
 *
 * <p>Both may be left empty (no admin is created), but a value that is set must be usable: {@code @Validated} stops
 * startup with a readable message for an invalid email, a password shorter than 8 characters (the same minimum as
 * registration) or longer than BCrypt's 72 bytes (which would otherwise fail inside BCrypt with an obscure error).
 */
@Validated
@ConfigurationProperties("seatlock.admin")
public record AdminProperties(
        @Email(message = "ADMIN_EMAIL must be an email address") @Size(max = 254) String email,
        @MaxUtf8Bytes(value = 72, message = "ADMIN_PASSWORD must be at most 72 bytes (BCrypt's limit)") String password,
        @Size(max = 100) String name) {

    public boolean isConfigured() {
        return email != null && !email.isBlank() && password != null && !password.isBlank();
    }

    /** An empty password means "no bootstrap admin"; a set one needs the registration minimum of 8 characters. */
    @AssertTrue(message = "ADMIN_PASSWORD must be at least 8 characters")
    public boolean isPasswordLongEnough() {
        return password == null || password.isEmpty() || password.length() >= 8;
    }

    @Override
    public String toString() {
        return "AdminProperties[email=" + email + ", password=***, name=" + name + "]";
    }
}
