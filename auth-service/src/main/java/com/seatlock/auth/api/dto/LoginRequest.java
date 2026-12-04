package com.seatlock.auth.api.dto;

import com.seatlock.auth.api.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of {@code POST /api/v1/auth/login}. */
public record LoginRequest(
        @NotBlank @Size(max = 254) String email,
        @NotBlank @MaxUtf8Bytes(72) String password) {

    @Override
    public String toString() {
        return "LoginRequest[email=" + email + ", password=***]";
    }
}
