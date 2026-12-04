package com.seatlock.common.error;

import java.net.URI;

/**
 * The {@code type} URIs used in RFC 7807 problem responses ({@code application/problem+json}) across SeatLock.
 *
 * <p>Clients branch on {@code type}, never on the human-readable {@code title}/{@code detail}. URNs are used instead
 * of http URLs because we do not host documentation pages for them; RFC 7807 allows any URI.
 */
public final class ProblemTypes {

    public static final String PREFIX = "urn:seatlock:problem:";

    public static final URI VALIDATION_FAILED = of("validation-failed");
    public static final URI UNAUTHORIZED = of("unauthorized");
    public static final URI FORBIDDEN = of("forbidden");
    public static final URI NOT_FOUND = of("not-found");
    public static final URI CONFLICT = of("conflict");
    public static final URI INTERNAL_ERROR = of("internal-error");

    private ProblemTypes() {
        // constants and factory only
    }

    /** Builds a type URI such as {@code urn:seatlock:problem:email-already-registered}. */
    public static URI of(String slug) {
        return URI.create(PREFIX + slug);
    }
}
