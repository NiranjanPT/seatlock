package com.seatlock.common.security;

/**
 * User roles, shared by every service so the JWT {@code role} claim and every {@code hasRole(...)} check use the same
 * names. Spring Security authorities are {@code "ROLE_" + name()}.
 */
public enum Role {
    USER,
    ADMIN;

    /** The Spring Security authority name for this role, e.g. {@code ROLE_ADMIN}. */
    public String authority() {
        return "ROLE_" + name();
    }
}
