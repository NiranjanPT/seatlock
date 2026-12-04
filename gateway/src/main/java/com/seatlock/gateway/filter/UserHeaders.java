package com.seatlock.gateway.filter;

import com.seatlock.common.security.jwt.AccessTokenClaims;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpHeaders;

/**
 * The identity headers the gateway adds for backends ({@code X-User-Id}, {@code X-User-Roles}).
 *
 * <p>Anything starting with {@code X-User-} that a client sends is removed first, on every route: otherwise a client
 * could claim {@code X-User-Roles: ADMIN} and a service that trusted the header would believe it. The services do not
 * trust these headers anyway (they re-validate the JWT, decision 6); the headers are a convenience for logging and for
 * future consumers, and they are only ever set from a verified token.
 */
public final class UserHeaders {

    public static final String PREFIX = "x-user-";
    public static final String USER_ID = "X-User-Id";
    public static final String USER_ROLES = "X-User-Roles";

    private UserHeaders() {
    }

    /** Removes every header whose name starts with {@code X-User-}, in any letter case. */
    public static void strip(HttpHeaders headers) {
        List<String> spoofed = headers.headerNames().stream()
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(PREFIX))
                .toList();
        spoofed.forEach(headers::remove);
    }

    /** Strips client values, then sets the identity from a verified token (if there is one). */
    public static void replace(HttpHeaders headers, AccessTokenClaims claims) {
        strip(headers);
        if (claims != null) {
            headers.set(USER_ID, claims.userId().toString());
            headers.set(USER_ROLES, claims.role().name());
        }
    }
}
