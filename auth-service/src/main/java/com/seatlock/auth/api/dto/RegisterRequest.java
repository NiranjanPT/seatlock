package com.seatlock.auth.api.dto;

import com.seatlock.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/v1/auth/register}. */
public record RegisterRequest(
        @NotBlank @Size(max = 100) String name,
        @NotBlank @Email @Size(max = 254) String email,
        // 8 characters minimum; 72 bytes maximum because BCrypt ignores everything after that
        @NotBlank @Size(min = 8) @MaxUtf8Bytes(72) String password) {

    /** Never print the password, e.g. in a debug log of the request. */
    @Override
    public String toString() {
        return "RegisterRequest[name=" + name + ", email=" + email + ", password=***]";
    }
}
