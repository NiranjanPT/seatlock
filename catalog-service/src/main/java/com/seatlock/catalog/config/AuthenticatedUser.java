package com.seatlock.catalog.config;

import com.seatlock.common.security.Role;
import java.util.UUID;

/**
 * The principal put into the SecurityContext once an access token has been verified. Controllers receive it with
 * {@code @AuthenticationPrincipal}. It comes only from the verified JWT, never from {@code X-User-*} headers.
 */
public record AuthenticatedUser(UUID id, String email, String name, Role role) {
}
