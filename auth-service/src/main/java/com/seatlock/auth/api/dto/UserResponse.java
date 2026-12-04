package com.seatlock.auth.api.dto;

import com.seatlock.common.security.Role;
import java.time.Instant;
import java.util.UUID;

/** A user's public profile: everything except the password hash and internal columns. */
public record UserResponse(UUID id, String name, String email, Role role, Instant createdAt) {
}
