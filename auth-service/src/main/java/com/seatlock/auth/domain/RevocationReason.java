package com.seatlock.auth.domain;

/** Why a refresh token was revoked (column {@code refresh_tokens.revoked_reason}). */
public enum RevocationReason {

    /**
     * Exchanged for a new token by {@code /auth/refresh}. Presenting it again means someone holds a copy: the client
     * and an attacker cannot be told apart, so the whole family is revoked (reuse detection).
     */
    ROTATED,

    /**
     * Its session was ended on purpose: by {@code /auth/logout}, or for all of the admin's sessions when the admin
     * password is rotated. Presenting it again is a stale client, not theft.
     */
    LOGOUT,

    /** Revoked because another token of its family was reused. */
    REUSE
}
