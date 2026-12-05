package com.seatlock.common.error;

import java.net.URI;
import java.util.Locale;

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

    /**
     * The type slug of an HTTP-level error that has no SeatLock-specific type: a wrong method, an unreadable body, an
     * unknown path. One rule for the gateway and every service, so a client sees the same {@code type} whichever of
     * them answered:
     * <ul>
     *   <li>404 → {@code not-found}</li>
     *   <li>any 5xx → {@code internal-error}</li>
     *   <li>otherwise the reason phrase in kebab case: "Method Not Allowed" → {@code method-not-allowed}</li>
     * </ul>
     *
     * @param status       the HTTP status code
     * @param reasonPhrase its standard reason phrase, e.g. from Spring's {@code HttpStatus}; null or blank → "error"
     */
    public static String slugForStatus(int status, String reasonPhrase) {
        if (status == 404) {
            return "not-found";
        }
        if (status >= 500) {
            return "internal-error";
        }
        if (reasonPhrase == null || reasonPhrase.isBlank()) {
            return "error";
        }
        // Locale.ROOT: in a Turkish locale "I".toLowerCase() would be a dotless i
        return reasonPhrase.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
    }
}
