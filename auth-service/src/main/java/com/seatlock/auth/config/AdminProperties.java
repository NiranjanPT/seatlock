package com.seatlock.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code seatlock.admin.*}: the bootstrap ADMIN account, from {@code ADMIN_EMAIL} / {@code ADMIN_PASSWORD}.
 * There are no defaults: a default admin password in the code would be a well-known backdoor.
 */
@ConfigurationProperties("seatlock.admin")
public record AdminProperties(String email, String password, String name) {

    public boolean isConfigured() {
        return email != null && !email.isBlank() && password != null && !password.isBlank();
    }

    @Override
    public String toString() {
        return "AdminProperties[email=" + email + ", password=***, name=" + name + "]";
    }
}
