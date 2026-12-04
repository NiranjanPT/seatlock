package com.seatlock.auth.api;

import com.seatlock.auth.api.dto.LoginRequest;
import com.seatlock.auth.api.dto.LogoutRequest;
import com.seatlock.auth.api.dto.RefreshRequest;
import com.seatlock.auth.api.dto.RegisterRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.api.dto.UserResponse;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.service.AuthService;
import com.seatlock.auth.service.TokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Authentication", description = "Register, log in, refresh and revoke tokens")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final TokenService tokenService;
    private final UserMapper userMapper;

    public AuthController(AuthService authService, TokenService tokenService, UserMapper userMapper) {
        this.authService = authService;
        this.tokenService = tokenService;
        this.userMapper = userMapper;
    }

    @Operation(summary = "Create a USER account")
    @ApiResponse(responseCode = "201", description = "Account created")
    @ApiResponse(responseCode = "400", description = "Invalid request body")
    @ApiResponse(responseCode = "409", description = "Email already registered")
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        User user = authService.register(request.name(), request.email(), request.password());
        // The new resource is the caller's own profile once they log in
        return ResponseEntity.created(URI.create("/api/v1/users/me")).body(userMapper.toResponse(user));
    }

    @Operation(summary = "Log in", description = "Returns an access token (15 min) and a refresh token (7 days).")
    @ApiResponse(responseCode = "200", description = "Logged in")
    @ApiResponse(responseCode = "401", description = "Invalid email or password")
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return TokenResponse.from(authService.login(request.email(), request.password()));
    }

    @Operation(summary = "Exchange a refresh token for a new token pair",
            description = "Refresh tokens rotate: each one can be used once. Reusing an old one revokes the session.")
    @ApiResponse(responseCode = "200", description = "New token pair")
    @ApiResponse(responseCode = "401", description = "Refresh token invalid, expired or already used")
    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return TokenResponse.from(tokenService.rotate(request.refreshToken()));
    }

    @Operation(summary = "Log out", description = "Revokes the session's refresh tokens. Always 204 (idempotent). "
            + "Already-issued access tokens stay valid until they expire (at most 15 minutes).")
    @ApiResponse(responseCode = "204", description = "Logged out")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody LogoutRequest request) {
        tokenService.revoke(request.refreshToken());
    }
}
